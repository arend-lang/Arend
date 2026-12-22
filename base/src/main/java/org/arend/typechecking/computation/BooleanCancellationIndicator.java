package org.arend.typechecking.computation;

public class BooleanCancellationIndicator implements CancellationIndicator {
    public volatile boolean isCancelled = false;

    @Override
    public boolean isCanceled() {
        return isCancelled;
    }

    @Override
    public void cancel() {
        isCancelled = true;
    }
}
