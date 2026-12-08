package com.lanuka.devhelper.es.sync;

/** One execution record of a sync task (kept in memory, newest kept list). */
public class SyncRun {

    public String id;
    public String taskId;
    public String taskName;
    public long startTime;
    public long endTime;
    public String status; // running | success | failed
    public long synced;
    public String error;

    public long tookMillis() {
        return endTime > 0 ? endTime - startTime : System.currentTimeMillis() - startTime;
    }
}
