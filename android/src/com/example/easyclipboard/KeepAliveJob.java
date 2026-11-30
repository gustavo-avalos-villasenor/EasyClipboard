package com.example.easyclipboard;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/** Cada 15 min: si el sistema mató el servicio, lo vuelve a arrancar (permitido al estar exento de optimización de batería). */
public final class KeepAliveJob extends JobService {
    static void schedule(Context c) {
        JobInfo job = new JobInfo.Builder(1, new ComponentName(c, KeepAliveJob.class))
            .setPeriodic(15 * 60 * 1000L).setPersisted(true).build();
        c.getSystemService(JobScheduler.class).schedule(job);
    }

    @Override public boolean onStartJob(JobParameters p) {
        if (!SyncService.isAlive()) SyncService.start(this);
        return false;
    }

    @Override public boolean onStopJob(JobParameters p) { return false; }
}
