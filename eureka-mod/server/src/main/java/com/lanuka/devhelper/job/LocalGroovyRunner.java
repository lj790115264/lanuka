package com.lanuka.devhelper.job;

import com.lanuka.devhelper.cli.CliService;
import com.lanuka.devhelper.cli.GroovyCliHelper;
import com.lanuka.devhelper.config.DevHelperProperties;
import groovy.lang.Binding;
import groovy.lang.Closure;
import groovy.lang.GroovyShell;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.io.PrintWriter;
import java.io.Writer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * In-process Groovy job runner: evaluates a script with the "cli" binding
 * (service invocation via the Eureka registry), "params" (trigger params) and
 * "log" (rolling log). Lives entirely inside this server process, so triggers
 * need no xxl-job executor online.
 *
 * Execution model mirrors the manual-trigger pipeline: a fresh logId per run,
 * triggerCode=200 on accept, handleCode filled in via applyCallback when the
 * script ends (success / script error / timeout / kill). kill and the
 * executorTimeout watchdog interrupt the worker thread and raise a stop flag
 * that the cli binding checks on every call - a script that never calls cli
 * and swallows interrupts can still run to completion (documented limitation).
 */
@Component
public class LocalGroovyRunner {

    private static final Logger log = LoggerFactory.getLogger(LocalGroovyRunner.class);

    /** Address marker distinguishing local runs in trigger records. */
    public static final String LOCAL_ADDRESS = "local";
    /** Handler label shown in the trigger history for local runs. */
    public static final String LOCAL_HANDLER = "localGroovy";
    /** App label for local runs (no xxl-job executor involved). */
    public static final String LOCAL_APPNAME = "devhelper-local";

    private final DevHelperProperties props;
    private final JobTriggerLog triggerLog;
    private final LocalJobLogStore logStore;
    private final CliService cliService;

    /** Two workers: enough for manual-trigger scenarios, bounded against runaway scripts. */
    private final ExecutorService workers = Executors.newFixedThreadPool(2, namedFactory("devhelper-groovy"));
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(
            namedFactory("devhelper-groovy-watchdog"));
    private final ConcurrentHashMap<Long, Execution> running = new ConcurrentHashMap<>();

    private static class Execution {
        /** The pooled thread running the script; set again inside run(). */
        volatile Thread worker;
        final AtomicBoolean stop = new AtomicBoolean();
        final AtomicBoolean finished = new AtomicBoolean();
    }

    public LocalGroovyRunner(DevHelperProperties props, JobTriggerLog triggerLog,
                             LocalJobLogStore logStore, CliService cliService) {
        this.props = props;
        this.triggerLog = triggerLog;
        this.logStore = logStore;
        this.cliService = cliService;
    }

    /**
     * Submit one local Groovy run. Never throws: validation errors become a
     * failed trigger record, same convention as JobTriggerService.trigger().
     */
    public JobTriggerLog.Record submit(String glueSource, String executorParams, int executorTimeout) {
        JobTriggerLog.Record rec = triggerLog.begin(LOCAL_APPNAME, LOCAL_ADDRESS, LOCAL_HANDLER,
                executorParams == null ? "" : executorParams, JobTriggerService.BLOCK_SERIAL,
                executorTimeout, JobTriggerService.GLUE_GROOVY, glueSource);
        logStore.open(rec.logId);
        triggerLog.markTriggered(rec, XxlReturn.SUCCESS_CODE, "accepted by local groovy runner");
        Execution exec = new Execution();
        workers.submit(() -> run(rec, exec));
        return rec;
    }

    private void run(JobTriggerLog.Record rec, Execution exec) {
        exec.worker = Thread.currentThread();
        running.put(rec.logId, exec);
        if (rec.executorTimeout > 0) {
            ScheduledFuture<?> watchdogTask = watchdog.schedule(() -> {
                if (exec.stop.compareAndSet(false, true)) {
                    logStore.append(rec.logId, "[devhelper] executorTimeout reached (" + rec.executorTimeout
                            + "s), interrupting script");
                    exec.worker.interrupt();
                }
            }, rec.executorTimeout, TimeUnit.SECONDS);
            try {
                executeScript(rec, exec);
            } finally {
                watchdogTask.cancel(false);
            }
        } else {
            executeScript(rec, exec);
        }
        running.remove(rec.logId);
        Thread.interrupted(); // clear the interrupt flag so pooled threads stay clean
    }

    private void executeScript(JobTriggerLog.Record rec, Execution exec) {
        try {
            Binding binding = new Binding();
            binding.setVariable("cli", new GroovyCliHelper(cliService, exec.stop::get));
            binding.setVariable("params", rec.executorParams);
            // A groovy.lang.Closure so scripts can call it as log("...") / log(obj).
            // doCall is dispatched dynamically by Closure; it is not a supertype method.
            binding.setVariable("log", new Closure<Void>(null) {
                @SuppressWarnings("unchecked")
                public Void doCall(Object... args) {
                    for (Object o : args) {
                        logStore.append(rec.logId, o == null ? "null" : String.valueOf(o));
                    }
                    return null;
                }
            });
            // println() honors an "out" PrintWriter in the binding; route it to the
            // job log too, skipping bare line separators (PrintWriter.println writes
            // the newline as a separate write).
            Writer logWriter = new Writer() {
                @Override
                public void write(char[] cbuf, int off, int len) {
                    String s = new String(cbuf, off, len);
                    if (len <= 2 && s.matches("[\\r\\n]+")) {
                        return;
                    }
                    logStore.append(rec.logId, s);
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            };
            binding.setVariable("out", new PrintWriter(logWriter, true));

            new GroovyShell(binding).evaluate(rec.glueSource);
            finish(rec, exec, XxlReturn.SUCCESS_CODE, "local groovy finished");
            log.info("[JOB] local groovy logId={} finished", rec.logId);
        } catch (Throwable e) {
            String msg = exec.stop.get() && isInterruption(e)
                    ? "groovy job stopped (killed or timed out)"
                    : "script error: " + rootMessage(e);
            finish(rec, exec, XxlReturn.FAIL_CODE, msg);
            log.warn("[JOB] local groovy logId={} failed: {}", rec.logId, msg);
        }
    }

    private void finish(JobTriggerLog.Record rec, Execution exec, int code, String msg) {
        if (exec.finished.compareAndSet(false, true)) {
            logStore.end(rec.logId);
            triggerLog.applyCallback(rec.logId, code, msg);
        }
    }

    /** Kill one running script: stop flag first (cli calls abort), then interrupt. */
    public boolean kill(long logId) {
        Execution exec = running.get(logId);
        if (exec == null) {
            return false;
        }
        if (exec.stop.compareAndSet(false, true)) {
            logStore.append(logId, "[devhelper] killed by user");
            exec.worker.interrupt();
        }
        return true;
    }

    public boolean isRunning(long logId) {
        return running.containsKey(logId);
    }

    private static boolean isInterruption(Throwable t) {
        return t instanceof InterruptedException || t instanceof java.io.InterruptedIOException
                || t instanceof java.nio.channels.ClosedByInterruptException
                || (t.getCause() != null && isInterruption(t.getCause()));
    }

    private static String rootMessage(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur.getMessage() == null ? cur.getClass().getName() : cur.getMessage();
    }

    private static ThreadFactory namedFactory(String prefix) {
        return r -> {
            Thread t = new Thread(r, prefix + "-" + System.nanoTime());
            t.setDaemon(true);
            return t;
        };
    }

    @PreDestroy
    public void shutdown() {
        workers.shutdownNow();
        watchdog.shutdownNow();
    }
}
