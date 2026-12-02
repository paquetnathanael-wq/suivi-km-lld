package fr.kmlld.suivi;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Tâche périodique (toutes les semaines) qui lance la sauvegarde automatique. */
public class BackupJobService extends JobService {
    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(() -> {
            Backup.run(getApplicationContext());
            jobFinished(params, false);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true; // reprogrammer si interrompue
    }
}
