/*
 * Dashboard de observabilidad. Todo lo que muestra sale de la aplicacion en vivo:
 *   /actuator/health               estado
 *   /api/monitoring/summary        foto actual (Micrometer)
 *   /api/monitoring/timeseries     muestras periodicas tomadas en el servidor (cada 5 s)
 *   /api/monitoring/logs           ultimas lineas de log (appender Logback en memoria)
 *   /api/monitoring/traces[/{id}]  spans OpenTelemetry (SpanExporter en memoria)
 * Las series vienen del servidor, no se acumulan en el navegador: al recargar la pagina, o con
 * varias pestanas abiertas, todas ven la misma historia.
 */
(() => {
    'use strict';

    const css = getComputedStyle(document.body);
    const color = name => css.getPropertyValue(name).trim();
    const C = {
        s1: color('--series-1'), s2: color('--series-2'), s3: color('--series-3'),
        good: color('--status-good'), warning: color('--status-warning'), serious: color('--status-serious'),
        critical: color('--status-critical'), text: color('--text-primary'), muted: color('--text-secondary'),
        grid: color('--grid'), surface: color('--surface-1')
    };

    const $ = id => document.getElementById(id);
    const state = { timer: null, selectedTrace: null, charts: {}, busy: false };

    // ---------- HTTP (sin autenticacion en esta version) ----------
    async function api(path, options = {}) {
        const headers = Object.assign({'Content-Type': 'application/json'}, options.headers || {});
        const response = await fetch(path, Object.assign({}, options, {headers}));
        const body = response.status === 204 ? null : await response.json().catch(() => null);
        if (!response.ok) {
            const error = new Error((body && body.message) || ('HTTP ' + response.status));
            error.status = response.status;
            error.body = body;
            throw error;
        }
        return body;
    }


    // ---------- Charts ----------
    Chart.defaults.color = C.muted;
    Chart.defaults.borderColor = C.grid;
    Chart.defaults.font.family = 'system-ui, "Segoe UI", Roboto, sans-serif';
    Chart.defaults.font.size = 11;
    Chart.defaults.animation = false;
    Chart.defaults.plugins.legend.labels.boxWidth = 10;
    Chart.defaults.plugins.legend.labels.boxHeight = 10;
    Chart.defaults.plugins.tooltip.backgroundColor = '#000000e6';
    Chart.defaults.plugins.tooltip.titleColor = C.text;
    Chart.defaults.plugins.tooltip.bodyColor = C.text;

    const timeAxis = {ticks: {maxTicksLimit: 6, maxRotation: 0}, grid: {display: false}};
    const valueAxis = (title, extra = {}) => Object.assign({
        beginAtZero: true, grid: {color: C.grid}, border: {display: false},
        title: {display: !!title, text: title}, ticks: {maxTicksLimit: 5}
    }, extra);

    function line(label, colorValue) {
        return {label, data: [], borderColor: colorValue, backgroundColor: colorValue, borderWidth: 2,
                pointRadius: 0, pointHoverRadius: 4, tension: 0.25};
    }

    function bar(label, colorValue) {
        return {label, data: [], backgroundColor: colorValue, borderColor: C.surface, borderWidth: {top: 2},
                borderRadius: 4, borderSkipped: 'bottom', maxBarThickness: 18};
    }

    function lineChart(id, datasets, yTitle, showLegend) {
        return new Chart($(id), {
            type: 'line',
            data: {labels: [], datasets},
            options: {
                maintainAspectRatio: false,
                interaction: {mode: 'index', intersect: false},
                plugins: {legend: {display: showLegend, position: 'top', align: 'end'}},
                scales: {x: timeAxis, y: valueAxis(yTitle)}
            }
        });
    }

    function stackedBarChart(id, datasets, yTitle) {
        return new Chart($(id), {
            type: 'bar',
            data: {labels: [], datasets},
            options: {
                maintainAspectRatio: false,
                interaction: {mode: 'index', intersect: false},
                plugins: {legend: {position: 'top', align: 'end'}},
                scales: {x: Object.assign({stacked: true}, timeAxis), y: valueAxis(yTitle, {stacked: true, ticks: {precision: 0}})}
            }
        });
    }

    function createCharts() {
        state.charts.rps = lineChart('c-rps', [line('Peticiones/s', C.s1)], 'req/s', false);
        state.charts.latency = lineChart('c-latency',
            [line('Media', C.s1), line('p95', C.s2), line('p99', C.s3)], 'ms', true);
        state.charts.errors = stackedBarChart('c-errors',
            [bar('4xx cliente', C.warning), bar('5xx servidor', C.critical)], 'respuestas');
        state.charts.tx = stackedBarChart('c-tx',
            [bar('Depósitos', C.s1), bar('Retiros', C.s2), bar('Transferencias', C.s3)], 'operaciones');
        state.charts.heap = lineChart('c-heap', [line('Heap usado (MB)', C.s1)], 'MB', false);
        state.charts.cpu = lineChart('c-cpu', [line('CPU proceso (%)', C.s1)], '%', false);
        state.charts.logs = stackedBarChart('c-logs',
            [bar('WARN', C.warning), bar('ERROR', C.critical)], 'líneas');
        state.charts.txTime = new Chart($('c-txTime'), {
            type: 'bar',
            data: {labels: ['Depósito', 'Retiro', 'Transferencia'],
                   datasets: [Object.assign(bar('p95 ms', C.s1), {backgroundColor: [C.s1, C.s2, C.s3]})]},
            options: {
                maintainAspectRatio: false, indexAxis: 'y',
                plugins: {legend: {display: false},
                          tooltip: {callbacks: {
                              label: ctx => 'p95 ' + ctx.parsed.x.toFixed(2) + ' ms',
                              afterLabel: ctx => (ctx.chart.$details || [])[ctx.dataIndex] || ''
                          }}},
                scales: {x: valueAxis('ms'), y: {grid: {display: false}}}
            }
        });
        state.charts.waterfall = new Chart($('c-waterfall'), {
            type: 'bar',
            data: {labels: [], datasets: [{label: 'span', data: [], backgroundColor: [], borderRadius: 3,
                                           borderSkipped: false, barPercentage: 0.7}]},
            options: {
                maintainAspectRatio: false, indexAxis: 'y',
                plugins: {legend: {display: false},
                          tooltip: {callbacks: {label: ctx => {
                              const [start, end] = ctx.raw;
                              return `inicio +${start.toFixed(2)} ms · duración ${(end - start).toFixed(2)} ms`;
                          }}}},
                scales: {x: valueAxis('ms desde el inicio de la traza'), y: {grid: {display: false},
                         ticks: {autoSkip: false, font: {family: 'ui-monospace, Consolas, monospace', size: 11}}}},
                onClick: (event, elements) => {
                    if (elements.length && state.spans) showSpan(state.spans[elements[0].index]);
                }
            }
        });
    }

    // ---------- Formato ----------
    const nf = new Intl.NumberFormat('es-CO', {maximumFractionDigits: 2});
    const fmt = n => (n === null || n === undefined || Number.isNaN(n)) ? '–' : nf.format(n);
    /** Porcentaje legible aunque sea muy pequeño: 1/51 854 se muestra 0,0019 %, no 0 %. */
    function pct(value) {
        if (!value) return '0 %';
        const digits = value >= 1 ? 2 : value >= 0.01 ? 3 : 4;
        const text = new Intl.NumberFormat('es-CO', {maximumFractionDigits: digits}).format(value);
        return (text === '0' ? '< 0,0001' : text) + ' %';
    }
    const timeLabel = iso => new Date(iso).toLocaleTimeString('es-CO', {hour12: false});
    function duration(seconds) {
        const s = Math.floor(seconds);
        const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60);
        return h ? `${h} h ${m} min` : m ? `${m} min ${s % 60} s` : `${s} s`;
    }
    function escapeHtml(value) {
        return String(value ?? '').replace(/[&<>"']/g, ch =>
            ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[ch]));
    }
    function setStat(id, text, cls) {
        const el = $(id);
        if (!el) return;
        el.textContent = text;
        el.className = el.className.replace(/\b(ok|warn|bad|muted)\b/g, '').trim();
        if (cls) el.classList.add(cls);
    }

    // ---------- Render ----------
    function renderHealth(health) {
        const el = $('health');
        const up = health && health.status === 'UP';
        el.textContent = '● Estado: ' + (health ? health.status : 'SIN RESPUESTA');
        el.className = 'status ' + (up ? 'status-up' : 'status-down');
        const db = health && health.components && health.components.db;
        if (db) $('s-db').title = 'BD ' + db.status + (db.details ? ' · ' + db.details.database : '');
    }

    function renderSummary(s) {
        setStat('s-uptime', duration(s.uptimeSeconds));
        setStat('s-requests', fmt(s.http.totalRequests));
        // p95/p99 de los ultimos 5 min, desde los mismos buckets que el grafico; null = sin trafico.
        const windowMin = Math.round(s.http.percentileWindowSeconds / 60);
        const windowRequests = s.http.percentileRequests;
        // Con menos de minSamples peticiones en la ventana, p95 y tasa no son una senal (1 de 1 = 100 %).
        const fewSamples = windowRequests > 0 && windowRequests < s.http.minSamples;
        const fewNote = `n=${fmt(windowRequests)} < ${s.http.minSamples}`;
        setStat('s-p95', s.http.p95Ms != null ? fmt(s.http.p95Ms) + ' ms' : 'sin tráfico', fewSamples ? 'muted' : null);
        $('s-avg').textContent = (fewSamples ? `${fewNote} · estimación · ` : '')
            + (s.http.p99Ms != null ? `p99 ${fmt(s.http.p99Ms)} ms · ` : '') + `máx ${fmt(s.http.maxMs)} ms`;
        $('s-avg').title = `${fmt(windowRequests)} peticiones en los últimos ${windowMin} min. `
            + 'p95/p99 son estimaciones desde los buckets del histograma (como histogram_quantile en Prometheus), '
            + 'acotadas al máximo observado: con pocas muestras la interpolación puede pasarse del máximo. '
            + `Media desde el arranque ${fmt(s.http.avgMs)} ms · máximo desde el arranque ${fmt(s.http.maxMs)} ms`;
        // SLI de disponibilidad: solo 5xx, en la misma ventana que el p95. Los 4xx se muestran aparte.
        const sli = windowRequests ? s.http.windowServerErrors * 100 / windowRequests : 0;
        const sliText = !windowRequests ? 'sin tráfico' : fewSamples ? `n = ${fmt(windowRequests)}` : pct(sli);
        setStat('s-errorRate', sliText, fewSamples || !windowRequests ? 'muted'
            : s.http.windowServerErrors > 0 ? 'bad' : 'ok');
        $('s-errors').textContent = (fewSamples ? `muestra insuficiente (< ${s.http.minSamples}) · ` : '')
            + `${fmt(s.http.windowServerErrors)} 5xx de ${fmt(windowRequests)} · `
            + `${fmt(s.http.windowClientErrors)} 4xx negocio (no cuentan)`;
        $('s-errors').title = `Con menos de ${s.http.minSamples} peticiones en ${windowMin} min la tasa solo puede `
            + 'dar saltos (1 de 1 = 100 %) y no es una señal. '
            + `Desde el arranque: ${fmt(s.http.serverErrors)} 5xx y ${fmt(s.http.clientErrors)} 4xx `
            + `de ${fmt(s.http.totalRequests)} peticiones`;

        // No completadas separadas como en el SLO: rechazos de negocio (4xx) frente a fallos del servidor (5xx).
        const sum = map => Object.values(map).reduce((a, b) => a + b, 0);
        const failed = sum(s.transactions.failed);
        setStat('s-txOk', fmt(sum(s.transactions.completed)));
        $('s-txRejected').innerHTML = `${fmt(sum(s.transactions.rejected))} rechazadas (4xx) · `
            + `<span class="${failed > 0 ? 'bad' : ''}">${fmt(failed)} fallidas (5xx)</span>`;

        // Conversor informativo COP -> USD/EUR con tasas fijas de configuracion.
        const fx = s.exchange;
        const rates = Object.entries(fx.copPerUnit).map(([c, r]) => `1 ${c} = ${fmt(r)} COP`).join(' · ');

        setStat('s-heap', fmt(s.jvm.heapUsedMb) + ' MB');
        // "Vivo tras GC": lo que sobrevive a la recoleccion. Si el heap usado sube pero esto no, no hay fuga.
        $('s-cpu').textContent = (s.jvm.liveAfterGcMb > 0 ? `vivo tras GC ${fmt(s.jvm.liveAfterGcMb)} MB · ` : '')
            + `CPU ${fmt(s.jvm.cpuPercent)} %`;
        $('s-cpu').title = `Máximo del heap: ${fmt(s.jvm.heapMaxMb)} MB · ${fmt(s.jvm.gcPauses)} pausas de GC`;
        setStat('s-db', `${fmt(s.database.active)} / ${fmt(s.database.max)}`,
            s.database.pending > 0 ? 'warn' : null);
        // Espera por una conexion del pool: si es alta, la latencia es saturacion del pool, no bloqueo.
        $('s-dbSub').textContent = (s.database.acquireP95Ms != null ? `espera conexión p95 ${fmt(s.database.acquireP95Ms)} ms · ` : '')
            + `${fmt(s.database.pending)} en cola`;

        renderTxTime(s.transactions);

        const typeLabels = {DEPOSIT: 'Depósitos', WITHDRAWAL: 'Retiros', TRANSFER: 'Transferencias'};
        $('volume').innerHTML = Object.entries(typeLabels).map(([type, label]) =>
            `<div><span class="muted">${label}</span><b>${fmt(s.transactions.volumeCopByType[type] || 0)}</b></div>`).join('');
        const reasons = [
            ...Object.entries(s.transactions.failureReasons).map(([k, v]) => [k, v, '5xx', 'bad']),
            ...Object.entries(s.transactions.rejectionReasons).map(([k, v]) => [k, v, '4xx', 'warn'])
        ];
        $('rejections').innerHTML = reasons.length
            ? reasons.map(([k, v, kind, cls]) => `<tr><td>${escapeHtml(k)}</td>`
                + `<td><span class="${cls}" title="${kind === '5xx' ? 'Fallo del servidor: cuenta para el SLO' : 'Rechazo de negocio: no cuenta para el SLO'}">${kind}</span></td>`
                + `<td class="num">${fmt(v)}</td></tr>`).join('')
            : '<tr><td class="empty">Todas completadas</td></tr>';

        $('endpoints').innerHTML = s.endpoints.length ? s.endpoints.map(e => `<tr>
            <td>${escapeHtml(e.method)}</td><td class="mono">${escapeHtml(e.uri)}</td>
            <td class="num">${fmt(e.count)}</td><td class="num">${fmt(e.errors)}</td>
            <td class="num">${fmt(e.avgMs)}</td><td class="num">${fmt(e.maxMs)}</td></tr>`).join('')
            : '<tr><td colspan="6" class="empty">Aún no hay peticiones a la API. Pulse «Generar tráfico».</td></tr>';

        const conversions = Object.entries(fx.conversions).map(([c, n]) => `${c}: ${fmt(n)}`).join(' · ');
        $('fxDetails').innerHTML = `
            <dt>Origen de la tasa</dt><dd>Tasas fijas (application.yml)</dd>
            <dt>Tasas vigentes</dt><dd>${escapeHtml(rates)}</dd>
            <dt>Conversiones servidas</dt><dd>${escapeHtml(conversions)}</dd>`;

        const codes = Object.entries(s.errorsByCode);
        $('errorCodes').innerHTML = codes.length
            ? codes.map(([k, v]) => `<tr><td class="mono">${escapeHtml(k)}</td><td class="num">${fmt(v)}</td></tr>`).join('')
            : '<tr><td class="empty">Sin errores</td></tr>';

        const levels = s.logLevels;
        $('logCounts').textContent = `Totales: ${fmt(levels.ERROR)} ERROR · ${fmt(levels.WARN)} WARN · ${fmt(levels.INFO)} INFO`;
    }

    /**
     * p95 de los ultimos 5 min por operacion: la media acumulada (la que se mostraba antes)
     * esconde justo las esperas largas.
     */
    function renderTxTime(tx) {
        const types = ['DEPOSIT', 'WITHDRAWAL', 'TRANSFER'];
        const chart = state.charts.txTime;
        chart.data.datasets[0].data = types.map(t => tx.p95ExecutionMs[t] ?? 0);
        chart.$details = types.map(t => tx.p95ExecutionMs[t] == null ? 'sin operaciones en 5 min'
            : `${fmt(tx.windowCount[t])} operaciones · media desde el arranque ${fmt(tx.avgExecutionMs[t])} ms`);
        chart.update();
    }

    function renderSeries(samples) {
        const labels = samples.map(p => timeLabel(p.timestamp));
        const set = (chart, ...series) => {
            chart.data.labels = labels;
            series.forEach((values, i) => chart.data.datasets[i].data = values);
            chart.update();
        };
        set(state.charts.rps, samples.map(p => p.requestsPerSecond));
        set(state.charts.latency, samples.map(p => p.avgLatencyMs), samples.map(p => p.p95LatencyMs),
            samples.map(p => p.p99LatencyMs));
        set(state.charts.errors, samples.map(p => p.clientErrors), samples.map(p => p.serverErrors));
        set(state.charts.tx, samples.map(p => p.transactions.DEPOSIT), samples.map(p => p.transactions.WITHDRAWAL),
            samples.map(p => p.transactions.TRANSFER));
        set(state.charts.heap, samples.map(p => p.heapUsedMb));
        set(state.charts.cpu, samples.map(p => p.cpuPercent));
        set(state.charts.logs, samples.map(p => p.logWarnings), samples.map(p => p.logErrors));
        const last = samples[samples.length - 1];
        $('s-rps').textContent = last ? `${fmt(last.requestsPerSecond)} req/s ahora` : 'esperando muestras…';
    }

    /** Redibuja solo si los datos cambiaron: asi un clic o una seleccion no se pierden en cada refresco. */
    function setHtmlIfChanged(id, data, html) {
        const signature = JSON.stringify(data);
        const el = $(id);
        if (el.dataset.signature === signature) return;
        el.dataset.signature = signature;
        el.innerHTML = html();
    }

    function traceStatusClass(t) {
        const status = Number(t.status);
        if (t.error || status >= 500) return 'bad';
        return status >= 400 ? 'warn' : 'ok';
    }

    function renderTraces(traces) {
        setHtmlIfChanged('traces', [traces, state.selectedTrace], () => traces.length ? traces.map(t => `
            <tr data-trace="${escapeHtml(t.traceId)}" class="${t.traceId === state.selectedTrace ? 'selected' : ''}">
                <td>${timeLabel(t.start)}</td>
                <td class="mono">${escapeHtml(t.rootName)}</td>
                <td class="num">${fmt(t.durationMs)} ms</td>
                <td class="num">${t.spanCount}</td>
                <td><span class="${traceStatusClass(t)}">${escapeHtml(t.status || (t.error ? 'error' : 'ok'))}</span></td>
            </tr>`).join('')
            : '<tr><td colspan="5" class="empty">Sin trazas todavía (los spans se exportan en lotes cada ~5 s).</td></tr>');
        autoOpenLatestError(traces);
    }

    /** Seleccion del usuario (clic en la lista, en un traceId del log o ?traceId=): desactiva la apertura automatica. */
    function pickTrace(traceId) {
        state.userPickedTrace = true;
        return openTrace(traceId);
    }

    /**
     * Mientras el usuario no elija una traza, la cascada muestra sola la traza con error mas reciente:
     * en la demo, tras el curl la cascada se abre sin buscarla.
     */
    function autoOpenLatestError(traces) {
        if (state.userPickedTrace) return;
        const latest = traces.find(t => traceStatusClass(t) === 'bad');
        if (latest && latest.traceId !== state.selectedTrace) openTrace(latest.traceId).catch(() => {});
    }

    /** ?traceId=<32 hex> en la URL del dashboard abre esa traza: se pega el traceId que devuelve el curl. */
    function openTraceFromUrl() {
        const traceId = new URLSearchParams(location.search).get('traceId');
        if (!traceId) return;
        if (!/^[0-9a-f]{32}$/i.test(traceId)) {
            showBanner('El parámetro traceId debe tener 32 caracteres hexadecimales.');
            return;
        }
        pickTrace(traceId)
            .then(() => $('c-waterfall').scrollIntoView({block: 'center'}))
            .catch(() => showBanner('Esa traza no está en memoria (o aún no se exportó: los spans salen en lotes cada ~5 s).'));
    }

    async function openTrace(traceId) {
        state.selectedTrace = traceId;
        document.querySelectorAll('#traces tr').forEach(tr => tr.classList.toggle('selected', tr.dataset.trace === traceId));
        const spans = await api('/api/monitoring/traces/' + encodeURIComponent(traceId));
        state.spans = spans;
        const t0 = Math.min(...spans.map(s => s.startEpochMicros));
        const depth = {};
        const byId = Object.fromEntries(spans.map(s => [s.spanId, s]));
        const levelOf = s => {
            if (depth[s.spanId] !== undefined) return depth[s.spanId];
            const parent = s.parentSpanId && byId[s.parentSpanId];
            return depth[s.spanId] = parent ? levelOf(parent) + 1 : 0;
        };
        const chart = state.charts.waterfall;
        chart.data.labels = spans.map(s => '  '.repeat(levelOf(s)) + s.name);
        chart.data.datasets[0].data = spans.map(s => {
            const start = (s.startEpochMicros - t0) / 1000;
            return [start, start + Math.max(s.durationMicros / 1000, 0.05)];
        });
        chart.data.datasets[0].backgroundColor = spans.map(s => s.error ? C.critical
            : s.kind === 'CLIENT' ? C.s2 : s.kind === 'SERVER' ? C.s1 : C.s3);
        chart.update();
        $('traceTitle').textContent = traceId;
        showSpan(spans.find(s => !s.parentSpanId || !byId[s.parentSpanId]) || spans[0]);
    }

    function showSpan(span) {
        const attributes = Object.entries(span.attributes).map(([k, v]) => `  ${k} = ${v}`).join('\n');
        $('spanDetails').textContent =
            `${span.name}  [${span.kind}]  ${(span.durationMicros / 1000).toFixed(2)} ms${span.error ? '  ERROR' : ''}\n` +
            `spanId=${span.spanId} parent=${span.parentSpanId || '-'}\n${attributes}\n\n` +
            'Azul: servidor HTTP · Naranja: llamada saliente (API de divisas) · Verde: operación interna · Rojo: error';
    }

    $('traces').addEventListener('click', event => {
        const row = event.target.closest('tr[data-trace]');
        if (row) pickTrace(row.dataset.trace).catch(() => showBanner('Esa traza ya no está en memoria (el buffer de trazas es acotado).'));
    });

    const SINCE_LABELS = {'5m': 'los últimos 5 min', '15m': 'los últimos 15 min', '1h': 'la última hora', all: 'toda la retención'};

    /** Campos estructurados del log (accountId, code, path...) como pares clave=valor. */
    function fieldChips(fields) {
        const entries = Object.entries(fields || {});
        return entries.length ? `<div class="fields">${entries.map(([k, v]) =>
            `<span class="chip"><span class="muted">${escapeHtml(k)}=</span>${escapeHtml(v)}</span>`
        ).join('')}</div>` : '';
    }

    function renderLogs(page, since) {
        const logs = page.entries;
        const shown = logs.length < page.matched ? ` (se muestran las ${fmt(logs.length)} más recientes)` : '';
        $('logMatched').textContent = `${fmt(page.matched)} coinciden en ${SINCE_LABELS[since] || since}${shown}`;
        const r = page.retention;
        $('logRetention').textContent = `· retención: WARN/ERROR ${fmt(r.errorRetained)}/${fmt(r.errorCapacity)}`
            + (r.oldestError ? ` desde ${timeLabel(r.oldestError)}` : '')
            + ` · INFO/DEBUG ${fmt(r.otherRetained)}/${fmt(r.otherCapacity)}`
            + (r.oldestOther ? ` desde ${timeLabel(r.oldestOther)}` : '');
        setHtmlIfChanged('logs', logs.map(l => l.sequence), () => logs.length ? logs.map(l => `
            <tr>
                <td>${timeLabel(l.timestamp)}</td>
                <td class="lvl lvl-${escapeHtml(l.level)}">${escapeHtml(l.level)}</td>
                <td title="${escapeHtml(l.logger)}">${escapeHtml(l.logger.split('.').pop())}</td>
                <td>${escapeHtml(l.message)}${fieldChips(l.fields)}${l.exception ? `<div class="stack">${escapeHtml(l.exception)}</div>` : ''}</td>
                <td>${l.traceId ? `<a class="trace-link" data-trace="${escapeHtml(l.traceId)}" title="${escapeHtml(l.traceId)}">${escapeHtml(l.traceId.slice(0, 12))}…</a>` : ''}</td>
                <td class="mono" title="${escapeHtml(l.correlationId || '')}">${escapeHtml((l.correlationId || '').slice(0, 13))}</td>
            </tr>`).join('')
            : '<tr><td colspan="6" class="empty">Sin líneas para este filtro en la ventana elegida</td></tr>');
    }

    /** Traduce la caja de busqueda a parametros del servidor: traceId, cid:correlationId o texto. */
    function logQuery() {
        const params = new URLSearchParams({limit: '200', since: $('logSince').value});
        const level = $('logLevel').value;
        const search = $('logSearch').value.trim();
        if (level) params.set('level', level);
        if (/^[0-9a-f]{32}$/i.test(search)) params.set('traceId', search);
        else if (/^cid:/i.test(search)) params.set('correlationId', search.slice(4).trim());
        else if (search) params.set('q', search);
        return params;
    }

    $('logs').addEventListener('click', event => {
        const link = event.target.closest('a[data-trace]');
        if (link) {
            pickTrace(link.dataset.trace).catch(() => showBanner('Esa traza no está en memoria (solo se trazan peticiones de negocio).'));
            document.getElementById('c-waterfall').scrollIntoView({behavior: 'smooth', block: 'center'});
        }
    });

    // ---------- Ciclo de refresco ----------
    async function refresh() {
        if (state.busy) return;
        state.busy = true;
        try {
            const query = logQuery();
            const [health, summary, series, traces, logs] = await Promise.all([
                fetch('/actuator/health').then(r => r.json()).catch(() => null),
                api('/api/monitoring/summary'),
                api('/api/monitoring/timeseries'),
                api('/api/monitoring/traces?limit=25'),
                api('/api/monitoring/logs?' + query)
            ]);
            renderHealth(health);
            renderSummary(summary);
            renderSeries(series);
            renderTraces(traces);
            renderLogs(logs, query.get('since'));
            if (state.readError) {      // la app volvio a responder: quitar solo el aviso de lectura
                hideBanner();
                state.readError = false;
            }
        } catch (error) {
            showError(error);
            renderHealth(null);
        } finally {
            state.busy = false;
        }
    }

    function stopTimer() {
        if (state.timer) clearInterval(state.timer);
        state.timer = null;
    }

    function schedule() {
        stopTimer();
        const ms = Number($('refreshInterval').value);
        if (ms > 0) state.timer = setInterval(refresh, ms);
    }

    /**
     * Aviso de una accion del usuario (generar trafico, provocar el bloqueo...): queda visible 20 s,
     * aunque el refresco periodico siga corriendo. El aviso de "no se pudo leer" lo quita el siguiente
     * refresco correcto.
     */
    let bannerTimer;
    function showBanner(text, isError) {
        const banner = $('banner');
        banner.textContent = text;
        banner.className = 'banner' + (isError ? ' error' : '');
        banner.hidden = false;
        state.readError = false;
        clearTimeout(bannerTimer);
        bannerTimer = setTimeout(hideBanner, 20000);
    }
    function hideBanner() { $('banner').hidden = true; }
    function showError(error) {
        showBanner('No se pudo leer la aplicación: ' + error.message, true);
        state.readError = true;
    }

    $('refreshInterval').addEventListener('change', schedule);
    $('refreshNow').addEventListener('click', refresh);
    $('logLevel').addEventListener('change', refresh);
    $('logSince').addEventListener('change', refresh);
    let searchDebounce;
    $('logSearch').addEventListener('input', () => { clearTimeout(searchDebounce); searchDebounce = setTimeout(refresh, 300); });

    // ---------- Generador de trafico real ----------
    const pick = list => list[Math.floor(Math.random() * list.length)];
    const amount = (min, max) => (Math.random() * (max - min) + min).toFixed(2);

    // Cuentas semilla de data.sql: esta version no tiene endpoint para listarlas.
    const ACTIVE_ACCOUNTS = ['1000000001', '1000000002', '2000000001', '3000000001'].map(n => ({accountNumber: n}));
    const BLOCKED_ACCOUNT = '3000000002';

    async function generateTraffic() {
        const button = $('generateTraffic');
        button.disabled = true;
        let ok = 0, failed = 0;
        try {
            const accounts = ACTIVE_ACCOUNTS;
            const references = [];
            // Importes en COP (moneda unica).
            const smallAmount = () => amount(10000, 200000);
            const operations = [];
            for (let i = 0; i < 24; i++) {
                const a = pick(accounts);
                let b = pick(accounts);
                while (b.accountNumber === a.accountNumber) b = pick(accounts);
                const roll = Math.random();
                if (roll < 0.35) {
                    operations.push(['/api/transactions/deposits', {accountNumber: a.accountNumber, amount: smallAmount(), description: 'Demo traffic'}]);
                } else if (roll < 0.6) {
                    operations.push(['/api/transactions/withdrawals', {accountNumber: a.accountNumber, amount: smallAmount(), description: 'Demo traffic'}]);
                } else if (roll < 0.85) {
                    operations.push(['/api/transactions/transfers', {sourceAccountNumber: a.accountNumber, targetAccountNumber: b.accountNumber, amount: smallAmount(), description: 'Demo traffic'}]);
                } else {
                    operations.push(['GET', '/api/transactions/history/' + a.accountNumber + '?size=5']);
                }
            }
            // Conversion informativa COP -> USD/EUR.
            operations.push(['GET', '/api/exchange/convert?amount=' + smallAmount() + '&to=' + pick(['USD', 'EUR'])]);
            // Casos de error deliberados, para ver errores, logs WARN y trazas fallidas.
            operations.push(['/api/transactions/withdrawals', {accountNumber: accounts[0].accountNumber, amount: '999999999.00', description: 'Insufficient funds (demo)'}]);
            operations.push(['/api/transactions/deposits', {accountNumber: accounts[0].accountNumber, amount: '-5'}]);
            operations.push(['GET', '/api/transactions/history/0000000000']);
            operations.push(['/api/transactions/deposits', {accountNumber: BLOCKED_ACCOUNT, amount: '10.00'}]);

            for (const op of operations) {
                try {
                    if (op[0] === 'GET') {
                        await api(op[1]);
                    } else {
                        const tx = await api(op[0], {method: 'POST', body: JSON.stringify(op[1]), headers: {'X-Correlation-Id': 'dashboard-demo-' + Date.now()}});
                        if (tx && tx.reference) references.push(tx.reference);
                    }
                    ok++;
                } catch (error) {
                    failed++;
                }
            }
            // Comprobante por referencia: la ultima operacion completada.
            if (references.length) {
                try { await api('/api/transactions/' + references[references.length - 1]); ok++; } catch (error) { failed++; }
            }
            showBanner(`Tráfico generado: ${ok} peticiones correctas y ${failed} rechazadas (esperado). Las gráficas se actualizan en el siguiente muestreo (~5 s).`);
        } catch (error) {
            showError(error);
        } finally {
            button.disabled = false;
            refresh();
        }
    }

    $('generateTraffic').addEventListener('click', generateTraffic);

    // ---------- Demo: conflicto de bloqueo (docs/demo-runbook.md) ----------
    async function provokeLockConflict() {
        const button = $('lockConflict');
        button.disabled = true;
        showBanner('Provocando el conflicto: otra operación retiene la cuenta DEMO-LOCK-001 durante 3 s y el depósito solo espera 2 s… (tarda ~3 s)');
        try {
            const tx = await api('/api/demo/lock-conflict', {method: 'POST', headers: {'X-Correlation-Id': 'dashboard-lock-' + Date.now()}});
            showBanner(`El depósito salió bien (${tx.reference}): la cuenta se liberó antes del timeout de 2 s.`);
        } catch (error) {
            if (error.status === 503) {
                const traceId = error.body && error.body.traceId;
                showBanner(`Error reproducido: 503 ${error.body.code}. Sigue el error: tarjeta «5xx» → Logs nivel ERROR → la cascada se abre en ~5 s (traceId ${traceId}).`, true);
                // Los spans se exportan en lotes cada ~5 s: se abre la traza cuando ya esta en memoria.
                if (traceId) setTimeout(() => pickTrace(traceId)
                    .then(() => $('c-waterfall').scrollIntoView({behavior: 'smooth', block: 'center'}))
                    .catch(() => {}), 5500);
            } else if (error.status === 404) {
                showBanner('La demo NO está activa: la aplicación se arrancó sin el perfil «local». Arránquela con --spring.profiles.active=local (docs/demo-runbook.md, sección 2).', true);
            } else {
                showError(error);
            }
        } finally {
            button.disabled = false;
            refresh();
        }
    }

    $('lockConflict').addEventListener('click', provokeLockConflict);

    // ---------- Inicio ----------
    async function start() {
        // Si la URL trae traceId, la apertura automatica no debe ganarle en el primer refresco. La traza se
        // abre despues de ese refresco para que su aviso (si no existe) no lo oculte el propio refresco.
        if (new URLSearchParams(location.search).has('traceId')) state.userPickedTrace = true;
        await refresh();
        openTraceFromUrl();
        schedule();
    }

    createCharts();
    start();
})();
