package io.lpdf;

import io.lpdf.internal.LpdfModule;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import run.endive.runtime.ImportValues;
import run.endive.runtime.Instance;
import run.endive.runtime.WasmInterruptedException;
import run.endive.wasi.WasiExitException;
import run.endive.wasi.WasiOptions;
import run.endive.wasi.WasiPreview1;
import run.endive.wasm.WasmEngineException;

/**
 * Runs the engine's WASI module on Endive: a fresh instance for each call, the request on its standard input and the
 * answer from its standard output, both in memory. The module is the engine's WASM compiled to JVM bytecode when the
 * SDK was built, which loads once and is shared by every engine and thread.
 */
final class WasmRunner {
    /** The engine's classes, as Endive's Maven plugin compiled them. */
    static final Supplier<Instance.Builder> ENGINE =
            () -> Instance.builder(LpdfModule.load()).withMachineFactory(LpdfModule::create);

    /** What a call runs, as its errors name it. */
    private static final String RENDER = "render";
    private static final String INVOICE_READ = "reading of the invoice";

    /** What {@code request} runs, as its errors name it: a stamp, a merge or a split by its method, any other a render. */
    private static String workOf(Map<String, Object> request) {
        return switch (String.valueOf(request.get("method"))) {
            case "stamp" -> "stamp";
            case "merge" -> "merge";
            case "split" -> "split";
            default -> RENDER;
        };
    }

    private final Supplier<Instance.Builder> module;
    private final int timeout;
    private final int maxMemoryMb;
    /** Whether the caller's options set the cap, so that the heap's error may advise a lower one. */
    private final boolean capOfOptions;

    /**
     * @param timeout     the seconds a call may run before it stops with an {@link EngineException}, or 0 for no limit
     * @param maxMemoryMb the megabytes a render may allocate
     */
    WasmRunner(int timeout, int maxMemoryMb) {
        this(ENGINE, timeout, maxMemoryMb);
    }

    /** A runner of {@code module} in place of the engine: for the tests, a module that runs long, or crashes. */
    WasmRunner(Supplier<Instance.Builder> module, int timeout, int maxMemoryMb) {
        this(module, timeout, maxMemoryMb, true);
    }

    private WasmRunner(Supplier<Instance.Builder> module, int timeout, int maxMemoryMb, boolean capOfOptions) {
        this.module = module;
        this.timeout = timeout;
        this.maxMemoryMb = maxMemoryMb;
        this.capOfOptions = capOfOptions;
    }

    /**
     * A runner of {@code module} for the calls that take no engine, such as
     * {@link LCrossIndustryInvoice#extractInvoiceData(byte[], ExtractInvoiceDataOptions)}: the default timeout and cap,
     * which no option of the caller's sets, so its heap's error advises more heap alone.
     */
    static WasmRunner withoutEngine(Supplier<Instance.Builder> module) {
        return new WasmRunner(module, EngineOptions.DEFAULT_TIMEOUT, EngineOptions.DEFAULT_MAX_MEMORY_MB, false);
    }

    // ── Calls ─────────────────────────────────────────────────────────────────

    /** The PDF of a render, a stamp or a merge: {@code request} with the clock and the cap added. */
    byte[] pdf(Map<String, Object> request) {
        // See now(): without it the engine cannot check the key's expiry at all.
        request.put("now", now());
        request.put("max_memory_mb", maxMemoryMb);
        var answer = Json.readObject(run(Json.write(request), workOf(request)));
        if (answer.containsKey("error")) throw new EngineException(String.valueOf(answer.get("error")));
        if (!(answer.get("pdf") instanceof String pdf)) throw new IllegalStateException("The engine's answer has no 'pdf'.");
        return Base64.getDecoder().decode(pdf);
    }

    /** The PDFs of a split, one a piece in order: {@code request} with the clock and the cap added. */
    List<byte[]> pdfs(Map<String, Object> request) {
        // See now(): without it the engine cannot check the key's expiry at all.
        request.put("now", now());
        request.put("max_memory_mb", maxMemoryMb);
        var answer = Json.readObject(run(Json.write(request), workOf(request)));
        if (answer.containsKey("error")) throw new EngineException(String.valueOf(answer.get("error")));
        if (!(answer.get("pdfs") instanceof List<?> pdfs)) throw new IllegalStateException("The engine's answer has no 'pdfs'.");
        return pdfs.stream().map(piece -> Base64.getDecoder().decode((String) piece)).toList();
    }

    /** The XML of a document tree, {@code json}. */
    String kitToXml(String json) {
        var answer = Json.readObject(run(Json.write(Map.of("method", "kit_to_xml", "input", json)), RENDER));
        if (answer.containsKey("error")) throw new EngineException(String.valueOf(answer.get("error")));
        if (!(answer.get("xml") instanceof String xml)) throw new IllegalStateException("The engine's answer has no 'xml'.");
        return xml;
    }

    /**
     * The engine's {@code extract_invoice_data}: the values of {@code invoiceXml} read through {@code invoiceMap}, or
     * the default map when it is null, as {@code { "data": …, "typed": […] }}.
     */
    Map<String, Object> extractInvoiceData(byte[] invoiceXml, String invoiceMap) {
        var request = new LinkedHashMap<String, Object>();
        request.put("method", "extract_invoice_data");
        request.put("max_memory_mb", maxMemoryMb);
        request.put("invoice_xml", Base64.getEncoder().encodeToString(invoiceXml));
        request.put("invoice_map", invoiceMap);
        var answer = Json.readObject(run(Json.write(request), INVOICE_READ));
        if (answer.containsKey("error")) throw new EngineException(String.valueOf(answer.get("error")));
        if (!(answer.get("data") instanceof Map)) throw new IllegalStateException("The engine's answer has no 'data'.");
        if (!(answer.get("typed") instanceof List)) throw new IllegalStateException("The engine's answer has no 'typed'.");
        return answer;
    }

    /** The engine's default invoice map, as XML text. */
    String defaultInvoiceMap() {
        var answer = Json.readObject(run(Json.write(Map.of("method", "default_invoice_map")), RENDER));
        if (!(answer.get("map") instanceof String map)) throw new IllegalStateException("The engine's answer has no 'map'.");
        return map;
    }

    /** What this build of the engine makes of {@code key}. */
    Map<String, Object> checkLicense(String key) {
        return Json.readObject(run(Json.write(Map.of("method", "check_license", "key", key, "now", now())), RENDER));
    }

    /**
     * The clock the engine checks a Community key's expiry against; a paid key's term is compared with the engine's
     * release date instead. The engine is WebAssembly and has no clock of its own, so a request without it has its
     * expiry check skipped, and an expired key would render without the attribution line. Sent on every call rather
     * than only when there is a key: the engine ignores it without one.
     */
    private static long now() {
        return Instant.now().getEpochSecond();
    }

    // ── Running ───────────────────────────────────────────────────────────────

    /**
     * The engine's answer to {@code request}, on the caller's thread. Past the timeout, a timer interrupts the thread,
     * which stops the module within about a millisecond, and the next call on any engine runs as usual. The errors of
     * the runner name the call as {@code what}: {@link #RENDER}, a stamp, a merge or a split ({@link #workOf}), or
     * {@link #INVOICE_READ}.
     */
    private String run(String request, String what) {
        if (timeout == 0) {
            try {
                return execute(request, what);
            } catch (WasmInterruptedException e) {
                throw interrupted(e, what);
            }
        }
        var deadline = new Deadline(Thread.currentThread());
        var timer = Timer.INSTANCE.schedule(deadline::expire, timeout, TimeUnit.SECONDS);
        try {
            return execute(request, what);
        } catch (WasmInterruptedException e) {
            if (deadline.finish()) {
                throw new EngineException("The " + what + " timed out after " + seconds(timeout) + ".", e);
            }
            throw interrupted(e, what);
        } finally {
            timer.cancel(false);
            // A deadline that passed just as the module finished interrupted nothing that runs; its flag is cleared.
            deadline.finish();
        }
    }

    private String execute(String request, String what) {
        var stdout = new ByteArrayOutputStream();
        var stderr = new ByteArrayOutputStream();
        var options = WasiOptions.builder()
                .withStdin(new ByteArrayInputStream(request.getBytes(StandardCharsets.UTF_8)))
                .withStdout(stdout)
                .withStderr(stderr)
                .build();
        try (var wasi = WasiPreview1.builder().withOptions(options).build()) {
            var instance = module.get()
                    .withImportValues(ImportValues.builder().addFunction(wasi.toHostFunctions()).build())
                    .withStart(false)
                    .build();
            instance.export("_start").apply();
        } catch (WasiExitException e) {
            if (e.exitCode() != 0) {
                throw new EngineException(EngineException.crashed(what), new IllegalStateException(
                        "the engine exited with " + e.exitCode() + ": " + stderr.toString(StandardCharsets.UTF_8)));
            }
        } catch (WasmInterruptedException e) {
            throw e;
        } catch (WasmEngineException | StackOverflowError e) {
            // A trap is a crash: a bug, or memory that ran out before the cap stopped the render. Each call has an
            // instance of its own, so the next one starts on a fresh engine.
            throw new EngineException(EngineException.crashed(what), e);
        } catch (OutOfMemoryError e) {
            // The engine's memory is on the JVM's heap, in pages Endive allocates as it grows, so a heap with less room
            // than the cap runs out first. The instance is dropped here, and its memory with it.
            var advice = capOfOptions
                    ? "give the JVM more heap (-Xmx) or set a lower maxMemoryMb."
                    : "give the JVM more heap (-Xmx).";
            throw new EngineException("The JVM's heap ran out during the " + what + ", before its cap of " + maxMemoryMb
                    + " MB stopped it: " + advice, e);
        }
        return stdout.toString(StandardCharsets.UTF_8);
    }

    /** The error of a call stopped by an interrupt other than its deadline's, such as the app's own, which stays set. */
    private static EngineException interrupted(WasmInterruptedException e, String what) {
        Thread.currentThread().interrupt();
        return new EngineException("The " + what + " was interrupted.", e);
    }

    private static String seconds(int count) {
        return count == 1 ? "1 second" : count + " seconds";
    }

    /** The deadline of one call: the timer interrupts the call's thread unless the call has finished. */
    private static final class Deadline {
        private final Thread thread;
        private boolean finished;
        private boolean expired;

        Deadline(Thread thread) {
            this.thread = thread;
        }

        synchronized void expire() {
            if (finished) return;
            expired = true;
            thread.interrupt();
        }

        /** Ends the call, so the timer interrupts nothing after it; true when it did interrupt, whose flag it clears. */
        synchronized boolean finish() {
            if (!finished && expired) Thread.interrupted();
            finished = true;
            return expired;
        }
    }

    /** One daemon thread that interrupts the calls past their deadline, for every engine. */
    private static final class Timer {
        static final ScheduledThreadPoolExecutor INSTANCE = create();

        private static ScheduledThreadPoolExecutor create() {
            var timer = new ScheduledThreadPoolExecutor(1, task -> {
                var thread = new Thread(task, "lpdf-timeout");
                thread.setDaemon(true);
                return thread;
            });
            timer.setRemoveOnCancelPolicy(true);
            return timer;
        }
    }
}
