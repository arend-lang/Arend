package org.arend.typechecking.runner

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.hints.declarative.impl.DeclarativeInlayHintsPassFactory
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.platform.util.progress.reportRawProgress
import com.intellij.platform.util.progress.reportSequentialProgress
import kotlinx.coroutines.*
import org.arend.arc.ArcViewService
import org.arend.error.DummyErrorReporter
import org.arend.ext.module.LongName
import org.arend.ext.module.ModuleLocation
import org.arend.server.ArendServerRequesterImpl
import org.arend.server.ArendServerService
import org.arend.toolWindow.errors.ArendMessagesService
import org.arend.typechecking.ArendBinaryCacheService
import org.arend.typechecking.CoroutineCancellationIndicator
import org.arend.typechecking.doubleChecker.ParallelCoreChecker
import org.arend.typechecking.error.NotificationErrorReporter
import org.arend.ext.module.FullName
import org.arend.naming.reference.TCDefReferable
import org.arend.term.concrete.Concrete
import org.arend.typechecking.visitor.ArendCheckerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@Service(Service.Level.PROJECT)
class RunnerService(private val project: Project, private val coroutineScope: CoroutineScope) {
    private fun runChecker(library: String?, isTest: Boolean, module: ModuleLocation?, definition: LongName?, onlyResolve: Boolean, checkerFactory: ArendCheckerFactory?, renamed: Map<TCDefReferable, TCDefReferable>?, bgAction: (() -> Unit)?, edtAction: (() -> Unit)?, isBackground: Boolean = false) =
        coroutineScope.launch {
            // Another check may have already typechecked these definitions, but it refreshes the editors only when it is finished.
            // Background checks are started by the highlighting, so they must not restart it if there is nothing new.
            val refresh = activeChecks.getAndIncrement() > 0 && !isBackground && !onlyResolve
            coroutineContext.job.invokeOnCompletion { activeChecks.decrementAndGet() }

            val message = module?.toString() ?: (library ?: "project")
            val server = project.service<ArendServerService>().server

            // Snapshot the errors before the run. The resolve phase may clear stale errors (e.g.
            // errors left under a recreated referable, or cascading errors whose real cause was
            // fixed elsewhere) without any definition being re-typechecked afterwards (updated == 0).
            // In that case we still have to refresh the editor highlighting, otherwise the red
            // underlining of the (now removed) errors would linger until the next edit, even though
            // the gutter status is already correct.
            fun errorSnapshot(): Map<ModuleLocation, List<Any>> =
                if (module == null) server.errorMap.mapValues { ArrayList(it.value) }
                else server.errorMap[module]?.let { mapOf(module to ArrayList(it)) } ?: emptyMap()
            val errorsBefore = errorSnapshot()

            withBackgroundProgress(project, "Checking $message") { reportSequentialProgress { reporter ->
                var cacheLoaded = false
                reporter.nextStep(1, "Loading binary cache") { reportRawProgress {
                    val cacheLibrary = module?.libraryName ?: library
                    try {
                        cacheLoaded = cacheLibrary != null && project.service<ArendBinaryCacheService>().loadCache(cacheLibrary)
                    } catch (e: ProcessCanceledException) {
                        throw e
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        LOG.warn("Failed to load binary cache for $cacheLibrary", e)
                    }
                } }

                val checker = reporter.nextStep(if (onlyResolve) 100 else 5, "Resolving $message") { reportRawProgress { reporter ->
                    if (module == null) {
                        ArendServerRequesterImpl(project).requestUpdate(server, library, isTest)
                    }
                    val checker = server.getCheckerFor(if (module == null) server.modules.filter { (library == null || it.libraryName == library) && (it.locationKind == ModuleLocation.LocationKind.SOURCE || isTest && it.locationKind == ModuleLocation.LocationKind.TEST) } else listOf(module))
                    checker.resolveAll(CoroutineCancellationIndicator(this), IntellijProgressReporter(reporter) { it.toString() })
                    checker
                } }

                if (checkerFactory == null) withContext(Dispatchers.EDT) {
                    project.service<ArendMessagesService>().update()
                }
                val updated = if (onlyResolve) false else reporter.nextStep(100, "Typechecking $message") {
                    reportRawProgress { reporter ->
                        val indicator = IntellijProgressReporter<List<Concrete.ResolvableDefinition>>(reporter) {
                            val ref = it.firstOrNull()?.data ?: return@IntellijProgressReporter null
                            val location = if (module == null) ref.location else null
                            (if (location == null) "" else "$location ") + ref.refLongName.toString()
                        }
                        val result = if (checkerFactory == null) {
                            checker.typecheck(if (definition == null || module == null) null else listOf(FullName(module, definition)), NotificationErrorReporter(project), CoroutineCancellationIndicator(this), indicator, ParallelCoreChecker.getDefaultNumberOfThreads())
                        } else {
                            checker.typecheck(FullName(module, definition!!), checkerFactory, renamed, DummyErrorReporter.INSTANCE, CoroutineCancellationIndicator(this), indicator)
                        }
                        if (bgAction != null) bgAction()
                        result
                    } > 0
                }

                val errorsChanged = checkerFactory == null && errorsBefore != errorSnapshot()
                if ((updated || errorsChanged || cacheLoaded || refresh) && checkerFactory == null) {
                    if (!ApplicationManager.getApplication().isUnitTestMode) {
                        if (module?.locationKind != ModuleLocation.LocationKind.GENERATED) {
                          DaemonCodeAnalyzer.getInstance(project).restart()
                          // The restart alone does not rerun inlay hints (axioms, goals, parameters):
                          // the declarative inlay pass is skipped while the PSI modification count is
                          // unchanged, and typechecking does not change it.
                          for (editor in EditorFactory.getInstance().allEditors) {
                              if (editor.project == project) {
                                  DeclarativeInlayHintsPassFactory.scheduleRecompute(editor, project)
                              }
                          }
                        }
                    }
                    withContext(Dispatchers.EDT) {
                        project.service<ArendMessagesService>().update()
                        if (edtAction != null) edtAction()
                    }
                } else if (edtAction != null) {
                    withContext(Dispatchers.EDT) {
                        edtAction()
                    }
                }
            } }
            project.serviceIfCreated<ArcViewService>()?.serverChanged()
        }

    fun runChecker(library: String?, isTest: Boolean, module: ModuleLocation?, definition: LongName?, onlyResolve: Boolean = false) =
        runChecker(library, isTest, module, definition, onlyResolve, null, null, null, null)

    fun runChecker(module: ModuleLocation, definition: LongName?) =
        runChecker(module.libraryName, module.locationKind == ModuleLocation.LocationKind.TEST, module, definition)

    fun runChecker(module: ModuleLocation, definition: LongName, checkerFactory: ArendCheckerFactory, renamed: Map<TCDefReferable, TCDefReferable>?, bgAction: (() -> Unit)?, edtAction: (() -> Unit)?) =
        runChecker(module.libraryName, module.locationKind == ModuleLocation.LocationKind.TEST, module, definition, false, checkerFactory, renamed, bgAction, edtAction)

    fun runChecker(module: ModuleLocation, onlyResolve: Boolean = false) =
        runChecker(module.libraryName, module.locationKind == ModuleLocation.LocationKind.TEST, module, null, onlyResolve)

    private val activeChecks = AtomicInteger()

    private val backgroundJobs = ConcurrentHashMap<ModuleLocation, Job>()

    /**
     * Runs a background check of [module], cancelling the previous background check of it if it is still running.
     * The new check supersedes it, so its results would be outdated anyway.
     */
    fun runBackgroundChecker(module: ModuleLocation): Job {
        val job = runChecker(module.libraryName, module.locationKind == ModuleLocation.LocationKind.TEST, module, null, false, null, null, null, null, true)
        backgroundJobs.put(module, job)?.cancel()
        job.invokeOnCompletion { backgroundJobs.remove(module, job) }
        return job
    }

    companion object {
        private val LOG = logger<RunnerService>()
    }
}