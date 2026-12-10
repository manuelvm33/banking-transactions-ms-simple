import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generador de carga por lotes a tasa constante para banking-transactions-ms-simple.
 *
 * <p>Solo ejercita las operaciones de {@code /api/transactions} (depositos, retiros,
 * transferencias, historial y comprobante por referencia), con importes en COP. No hay
 * autenticacion: usa las cuentas semilla 9000000001..9000000020 de {@code data.sql}.
 *
 * <p><b>Por que existe este generador:</b> la herramienta recomendada es JMeter, pero todavia no
 * tenemos acceso a ella. Mientras tanto se usa este generador manual; el plan equivalente de
 * JMeter ya esta preparado en {@code loadtest/jmeter/} para cuando haya acceso (mismas cuentas,
 * misma mezcla de operaciones), de modo que los resultados de ambos se puedan comparar.
 *
 * <p>Se ejecuta sin compilar ni dependencias (Java 21+):
 * <pre>
 *   java loadtest/LoadTest.java --plan 100,200,300,400,500 --step 30s
 * </pre>
 *
 * <h2>Modelo de carga</h2>
 * Modelo ABIERTO de tasa constante: en cada lote se lanzan exactamente R peticiones por segundo,
 * independientemente de lo que tarde el servidor (cada peticion va en su propio hilo virtual). Asi
 * se comporta el trafico real: los clientes no esperan a que el servidor termine con otros.
 *
 * <p>La latencia se mide desde el instante en que la peticion DEBIA salir segun la tasa, no desde
 * que salio. Si el generador o el servidor se atrasan, ese retraso cuenta como latencia (evita la
 * "coordinated omission", que hace que una prueba saturada parezca rapida).
 *
 * <p>Opciones: --base-url, --plan, --step, --warmup, --cooldown, --scenario
 * (mixed|deposit|withdrawal|transfer|history|reference), --accounts (1-20), --max-in-flight, --timeout, --out.
 */
public class LoadTest {

    // ------------------------------------------------------------------ configuracion
    record Config(String baseUrl, int[] plan, Duration step, Duration warmup, Duration cooldown, String scenario,
                  int accounts, int maxInFlight, Duration timeout, Path outDir) {

        static Config parse(String[] args) {
            Map<String, String> a = new LinkedHashMap<>();
            for (int i = 0; i < args.length - 1; i += 2) {
                a.put(args[i].replaceFirst("^--", ""), args[i + 1]);
            }
            String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            return new Config(
                    a.getOrDefault("base-url", "http://localhost:8080"),
                    Arrays.stream(a.getOrDefault("plan", "100,200,300,400,500").split(",")).map(String::trim)
                            .mapToInt(Integer::parseInt).toArray(),
                    duration(a.getOrDefault("step", "30s")),
                    duration(a.getOrDefault("warmup", "10s")),
                    duration(a.getOrDefault("cooldown", "5s")),
                    a.getOrDefault("scenario", "mixed"),
                    Integer.parseInt(a.getOrDefault("accounts", "20")),
                    Integer.parseInt(a.getOrDefault("max-in-flight", "3000")),
                    duration(a.getOrDefault("timeout", "10s")),
                    Path.of(a.getOrDefault("out", "loadtest/results/" + stamp)));
        }

        static Duration duration(String text) {
            text = text.trim().toLowerCase(Locale.ROOT);
            if (text.endsWith("ms")) return Duration.ofMillis(Long.parseLong(text.replace("ms", "")));
            if (text.endsWith("m")) return Duration.ofMinutes(Long.parseLong(text.replace("m", "")));
            return Duration.ofSeconds(Long.parseLong(text.replace("s", "")));
        }
    }

    // ------------------------------------------------------------------ resultado de cada peticion
    record Sample(String operation, int status, long latencyMicros, String error) {
        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    record StepResult(int targetRps, double seconds, long scheduled, long completed, long ok, long dropped,
                      int maxInFlight, double[] latencyMs, Map<String, Long> outcomes,
                      Map<String, double[]> latencyByOperation, Map<String, Object> server) {

        double achievedRps() {
            return completed / seconds;
        }

        double successPct() {
            return completed == 0 ? 0 : ok * 100.0 / completed;
        }
    }

    private static final Pattern STRING_FIELD = Pattern.compile("\"%s\"\\s*:\\s*\"([^\"]*)\"");
    private static final String JSON = "application/json";

    private final Config config;
    private final HttpClient client;
    private final List<String> accountNumbers = new ArrayList<>();
    /**
     * Ultimas referencias de operaciones completadas (buffer circular), para consultar comprobantes
     * con GET /api/transactions/{reference}.
     */
    private static final int MAX_REFERENCES = 1000;
    private final AtomicReferenceArray<String> references = new AtomicReferenceArray<>(MAX_REFERENCES);
    private final AtomicLong referenceCount = new AtomicLong();

    LoadTest(Config config) {
        this.config = config;
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .build();
    }

    public static void main(String[] args) throws Exception {
        Config config = Config.parse(args);
        LoadTest test = new LoadTest(config);
        log("Destino %s | escenario %s | plan %s rps x %ss", config.baseUrl(), config.scenario(),
                Arrays.toString(config.plan()), config.step().toSeconds());
        test.setUp();

        if (!config.warmup().isZero()) {
            log("Calentamiento: %d rps durante %ss (no se reporta)", config.plan()[0], config.warmup().toSeconds());
            test.runStep(config.plan()[0], config.warmup());
            Thread.sleep(config.cooldown().toMillis());
        }

        List<StepResult> results = new ArrayList<>();
        for (int rps : config.plan()) {
            log("Lote %d rps: %ss ...", rps, config.step().toSeconds());
            StepResult result = test.runStep(rps, config.step());
            results.add(result);
            printStep(result);
            Thread.sleep(config.cooldown().toMillis());
        }
        test.writeReport(results);
        System.exit(0);
    }

    // ------------------------------------------------------------------ preparacion de datos
    /**
     * Usa las cuentas semilla 9000000001..9000000020 (data.sql), todas en COP y con saldo alto.
     * Comprueba que existen consultando su historial.
     */
    private void setUp() throws Exception {
        if (config.accounts() < 2 || config.accounts() > 20) {
            throw new IllegalArgumentException("--accounts debe estar entre 2 y 20 (cuentas semilla de data.sql)");
        }
        for (int i = 0; i < config.accounts(); i++) {
            String number = String.valueOf(9_000_000_001L + i);
            HttpResponse<String> response = call("GET", "/api/transactions/history/" + number + "?size=1", null);
            if (response.statusCode() != 200) {
                throw new IllegalStateException("La cuenta semilla " + number + " no responde: HTTP " + response.statusCode());
            }
            accountNumbers.add(number);
        }
        log("Preparado: %d cuentas semilla (%s..%s)", accountNumbers.size(), accountNumbers.getFirst(),
                accountNumbers.getLast());
    }

    // ------------------------------------------------------------------ ejecucion de un lote
    private StepResult runStep(int rps, Duration duration) throws Exception {
        ConcurrentLinkedQueue<Sample> samples = new ConcurrentLinkedQueue<>();
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger maxInFlight = new AtomicInteger();
        LongAdder dropped = new LongAdder();
        long total = (long) rps * duration.toSeconds();
        double intervalNanos = 1_000_000_000.0 / rps;

        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            long start = System.nanoTime();
            long sent = 0;
            // El temporizador de Windows tiene ~1-15 ms de resolucion: en vez de dormir entre
            // peticiones, en cada vuelta se lanzan todas las que "ya tocaban" segun el reloj.
            while (sent < total) {
                long due = Math.min(total, (long) ((System.nanoTime() - start) / intervalNanos) + 1);
                for (; sent < due; sent++) {
                    long intended = start + (long) (sent * intervalNanos);
                    if (inFlight.get() >= config.maxInFlight()) {
                        dropped.increment();
                        continue;
                    }
                    int current = inFlight.incrementAndGet();
                    maxInFlight.accumulateAndGet(current, Math::max);
                    workers.submit(() -> {
                        try {
                            samples.add(execute(intended));
                        } finally {
                            inFlight.decrementAndGet();
                        }
                    });
                }
                TimeUnit.MILLISECONDS.sleep(1);
            }
            workers.shutdown();
            workers.awaitTermination(config.timeout().toSeconds() + 5, TimeUnit.SECONDS);
            double seconds = (System.nanoTime() - start) / 1e9;
            return summarize(rps, Math.max(seconds, duration.toSeconds()), total, samples, dropped.sum(),
                    maxInFlight.get());
        }
    }

    private Sample execute(long intendedStartNanos) {
        String[] op = nextOperation();
        try {
            HttpResponse<String> response = call(op[1], op[2], op[3]);
            long latency = (System.nanoTime() - intendedStartNanos) / 1000;
            if (response.statusCode() == 201) {
                String reference = field(response.body(), "reference");
                if (reference != null) {
                    references.set((int) (referenceCount.getAndIncrement() % MAX_REFERENCES), reference);
                }
            }
            String code = response.statusCode() >= 400 ? field(response.body(), "code") : null;
            return new Sample(op[0], response.statusCode(), latency, code);
        } catch (Exception ex) {
            long latency = (System.nanoTime() - intendedStartNanos) / 1000;
            return new Sample(op[0], 0, latency, ex.getClass().getSimpleName());
        }
    }

    /** [operacion, metodo, ruta, cuerpo]. Importes pequenos: los saldos no se agotan durante la prueba. */
    private String[] nextOperation() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        String scenario = config.scenario();
        if ("mixed".equals(scenario)) {
            int roll = random.nextInt(100);
            scenario = roll < 30 ? "deposit" : roll < 50 ? "withdrawal" : roll < 75 ? "transfer"
                    : roll < 90 ? "history" : "reference";
        }
        if ("reference".equals(scenario)) {
            long stored = Math.min(referenceCount.get(), MAX_REFERENCES);
            String reference = stored == 0 ? null : references.get((int) random.nextLong(stored));
            if (reference != null) {
                return new String[]{"reference", "GET", "/api/transactions/" + reference, null};
            }
            scenario = "history"; // aun no hay operaciones completadas que consultar
        }
        String a = accountNumbers.get(random.nextInt(accountNumbers.size()));
        // Importe en COP (moneda unica): entre 1.000 y 50.000 pesos, con centavos.
        String amount = "%d.%02d".formatted(random.nextInt(1_000, 50_000), random.nextInt(100));
        return switch (scenario) {
            case "deposit" -> new String[]{"deposit", "POST", "/api/transactions/deposits",
                    "{\"accountNumber\":\"%s\",\"amount\":%s}".formatted(a, amount)};
            case "withdrawal" -> new String[]{"withdrawal", "POST", "/api/transactions/withdrawals",
                    "{\"accountNumber\":\"%s\",\"amount\":%s}".formatted(a, amount)};
            case "transfer" -> {
                String b;
                do {
                    b = accountNumbers.get(random.nextInt(accountNumbers.size()));
                } while (b.equals(a));
                yield new String[]{"transfer", "POST", "/api/transactions/transfers",
                        "{\"sourceAccountNumber\":\"%s\",\"targetAccountNumber\":\"%s\",\"amount\":%s}"
                                .formatted(a, b, amount)};
            }
            case "history" -> new String[]{"history", "GET", "/api/transactions/history/" + a + "?size=10", null};
            default -> throw new IllegalArgumentException("Escenario desconocido: " + scenario);
        };
    }

    private HttpResponse<String> call(String method, String path, String body)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(config.baseUrl() + path))
                .timeout(config.timeout())
                .header("Accept", JSON)
                .header("X-Correlation-Id", "loadtest-" + Thread.currentThread().threadId());
        if (body != null) {
            builder.header("Content-Type", JSON).method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ estadisticas
    private StepResult summarize(int rps, double seconds, long scheduled, ConcurrentLinkedQueue<Sample> samples,
                                 long dropped, int maxInFlight) {
        List<Sample> list = new ArrayList<>(samples);
        Map<String, Long> outcomes = new TreeMap<>();
        Map<String, List<Long>> byOperation = new TreeMap<>();
        long ok = 0;
        long[] all = new long[list.size()];
        for (int i = 0; i < list.size(); i++) {
            Sample s = list.get(i);
            all[i] = s.latencyMicros();
            if (s.ok()) {
                ok++;
                outcomes.merge("2xx", 1L, Long::sum);
            } else {
                String key = s.status() == 0 ? "error de red: " + s.error() : s.status() + " " + s.error();
                outcomes.merge(key, 1L, Long::sum);
            }
            byOperation.computeIfAbsent(s.operation(), k -> new ArrayList<>()).add(s.latencyMicros());
        }
        Map<String, double[]> latencyByOperation = new TreeMap<>();
        byOperation.forEach((op, values) -> latencyByOperation.put(op,
                percentiles(values.stream().mapToLong(Long::longValue).toArray())));
        return new StepResult(rps, seconds, scheduled, list.size(), ok, dropped, maxInFlight, percentiles(all),
                outcomes, latencyByOperation, serverSnapshot());
    }

    /** [p50, p90, p95, p99, max, media] en milisegundos. */
    private static double[] percentiles(long[] micros) {
        if (micros.length == 0) return new double[6];
        Arrays.sort(micros);
        double mean = Arrays.stream(micros).average().orElse(0) / 1000.0;
        return new double[]{pct(micros, 50), pct(micros, 90), pct(micros, 95), pct(micros, 99),
                micros[micros.length - 1] / 1000.0, mean};
    }

    private static double pct(long[] sorted, double p) {
        int index = (int) Math.ceil(p / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, index))] / 1000.0;
    }

    /** CPU, memoria, hilos y pool de BD vistos por la propia aplicacion al terminar el lote. */
    private Map<String, Object> serverSnapshot() {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        try {
            String body = call("GET", "/api/monitoring/summary", null).body();
            snapshot.put("cpuProceso%", number(body, "cpuPercent"));
            snapshot.put("cpuSistema%", number(body, "systemCpuPercent"));
            snapshot.put("heapMB", number(body, "heapUsedMb"));
            snapshot.put("hilos", number(body, "threads"));
            snapshot.put("bdActivas", number(body, "active"));
            snapshot.put("p95Servidor_ms", number(body, "p95Ms"));
        } catch (Exception ex) {
            snapshot.put("error", ex.getMessage());
        }
        return snapshot;
    }

    // ------------------------------------------------------------------ salida
    private static void printStep(StepResult r) {
        double[] l = r.latencyMs();
        log("  -> %d/%d completadas (%.1f rps reales), exito %.2f%%, p50 %.1f ms, p95 %.1f ms, p99 %.1f ms, max %.0f ms, en vuelo max %d, descartadas %d",
                r.completed(), r.scheduled(), r.achievedRps(), r.successPct(), l[0], l[2], l[3], l[4], r.maxInFlight(),
                r.dropped());
        r.outcomes().forEach((k, v) -> { if (!"2xx".equals(k)) log("     %s: %d", k, v); });
        log("     servidor: %s", r.server());
    }

    private void writeReport(List<StepResult> results) throws IOException {
        Files.createDirectories(config.outDir());
        StringBuilder csv = new StringBuilder(
                "target_rps,segundos,programadas,completadas,ok,descartadas,rps_reales,exito_pct,p50_ms,p90_ms,p95_ms,p99_ms,max_ms,media_ms,en_vuelo_max,cpu_proceso_pct,cpu_sistema_pct,heap_mb\n");
        StringBuilder md = new StringBuilder();
        md.append("# Resultado de prueba de carga\n\n")
                .append("- Fecha: ").append(LocalDateTime.now().withNano(0)).append('\n')
                .append("- Destino: ").append(config.baseUrl()).append('\n')
                .append("- Escenario: `").append(config.scenario()).append("`, ").append(accountNumbers.size())
                .append(" cuentas, lotes de ").append(config.step().toSeconds()).append(" s\n")
                .append("- Equipo: ").append(Runtime.getRuntime().availableProcessors()).append(" procesadores logicos, Java ")
                .append(System.getProperty("java.version")).append(", ").append(System.getProperty("os.name")).append("\n\n")
                .append("| Objetivo rps | Reales rps | Completadas | Exito % | p50 ms | p90 ms | p95 ms | p99 ms | Max ms | En vuelo max | Descartadas | CPU proceso % | CPU sistema % |\n")
                .append("|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (StepResult r : results) {
            double[] l = r.latencyMs();
            md.append(String.format(Locale.ROOT, "| %d | %.1f | %d | %.2f | %.1f | %.1f | %.1f | %.1f | %.0f | %d | %d | %s | %s |%n",
                    r.targetRps(), r.achievedRps(), r.completed(), r.successPct(), l[0], l[1], l[2], l[3], l[4],
                    r.maxInFlight(), r.dropped(), r.server().get("cpuProceso%"), r.server().get("cpuSistema%")));
            csv.append(String.format(Locale.ROOT, "%d,%.1f,%d,%d,%d,%d,%.1f,%.2f,%.1f,%.1f,%.1f,%.1f,%.0f,%.1f,%d,%s,%s,%s%n",
                    r.targetRps(), r.seconds(), r.scheduled(), r.completed(), r.ok(), r.dropped(), r.achievedRps(),
                    r.successPct(), l[0], l[1], l[2], l[3], l[4], l[5], r.maxInFlight(), r.server().get("cpuProceso%"),
                    r.server().get("cpuSistema%"), r.server().get("heapMB")));
        }
        md.append("\n## p95 por operacion (ms)\n\n| Objetivo rps |");
        List<String> ops = results.stream().flatMap(r -> r.latencyByOperation().keySet().stream()).distinct().sorted().toList();
        ops.forEach(op -> md.append(' ').append(op).append(" |"));
        md.append("\n|---:|").append("---:|".repeat(ops.size())).append('\n');
        for (StepResult r : results) {
            md.append("| ").append(r.targetRps()).append(" |");
            ops.forEach(op -> {
                double[] l = r.latencyByOperation().get(op);
                md.append(String.format(Locale.ROOT, " %.1f |", l == null ? 0 : l[2]));
            });
            md.append('\n');
        }
        md.append("\n## Respuestas distintas de 2xx\n\n");
        for (StepResult r : results) {
            md.append("- ").append(r.targetRps()).append(" rps: ");
            Map<String, Long> errors = new TreeMap<>(r.outcomes());
            errors.remove("2xx");
            md.append(errors.isEmpty() ? "ninguna" : errors.toString()).append('\n');
        }
        Files.writeString(config.outDir().resolve("report.md"), md);
        Files.writeString(config.outDir().resolve("results.csv"), csv);
        log("Informe: %s", config.outDir().toAbsolutePath().resolve("report.md"));
    }

    // ------------------------------------------------------------------ utilidades
    private static String field(String json, String name) {
        Matcher m = Pattern.compile(STRING_FIELD.pattern().formatted(Pattern.quote(name))).matcher(json == null ? "" : json);
        return m.find() ? m.group(1) : null;
    }

    private static Object number(String json, String name) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*(-?[0-9.Ee+-]+)").matcher(json);
        return m.find() ? m.group(1) : "?";
    }

    private static void log(String format, Object... args) {
        System.out.printf("[%s] %s%n", LocalDateTime.now().toLocalTime().withNano(0), String.format(Locale.ROOT, format, args));
    }
}
