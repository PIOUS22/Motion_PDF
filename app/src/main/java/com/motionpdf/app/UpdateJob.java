package com.motionpdf.app;

import android.app.job.*;

public class UpdateJob extends JobService {
    @Override public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            String url = Updater.check();
            if (url != null) Updater.notifyUser(this, url);
            jobFinished(params, false);
        }).start();
        return true;
    }
    @Override public boolean onStopJob(JobParameters params) { return true; }
}
