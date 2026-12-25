package com.motionpdf.app;

import android.app.job.*;

public class UpdateJob extends JobService {
    @Override public boolean onStartJob(JobParameters p) {
        new Thread(() -> {
            int v = Updater.newer();
            if (v > 0) Updater.notify(this, v);
            jobFinished(p, v < 0);
        }).start();
        return true;
    }
    @Override public boolean onStopJob(JobParameters p) { return true; }
}
