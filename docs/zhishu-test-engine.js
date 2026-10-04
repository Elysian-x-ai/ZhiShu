/*
 * Browser-side test runners for the ZhiShu test workbench.
 *
 * Each runner accepts plain JSON and returns a deterministic result object.
 * The same input/output shape can later be used by the Spring Boot test API
 * and the Node/k6 runners; the page only owns orchestration and presentation.
 */
(function attachZhiShuTestEngine(global) {
  'use strict';

  function toFiniteNumber(value, label) {
    const number = Number(value);
    if (!Number.isFinite(number)) {
      throw new Error(`${label || '数值'}必须是有效数字`);
    }
    return number;
  }

  function asArray(value, label) {
    if (!Array.isArray(value)) {
      throw new Error(`${label || '数据'}必须是数组`);
    }
    return value;
  }

  function unique(values) {
    return Array.from(new Set((values || []).map(String)));
  }

  function percentile(values, percentileValue) {
    const sorted = values.filter(Number.isFinite).slice().sort((a, b) => a - b);
    if (!sorted.length) return null;
    const rank = (sorted.length - 1) * percentileValue;
    const lower = Math.floor(rank);
    const upper = Math.ceil(rank);
    if (lower === upper) return sorted[lower];
    return sorted[lower] + (sorted[upper] - sorted[lower]) * (rank - lower);
  }

  function parseCsv(text) {
    const lines = String(text || '')
      .split(/\r?\n/)
      .map(line => line.trim())
      .filter(Boolean);
    if (!lines.length) return [];
    const headers = lines[0].split(',').map(value => value.trim());
    return lines.slice(1).map(line => {
      const columns = line.split(',').map(value => value.trim());
      return Object.fromEntries(headers.map((header, index) => [header, columns[index] ?? '']));
    });
  }

  function parseText(text, runnerId) {
    const source = String(text || '').trim();
    if (!source) throw new Error('请先粘贴或上传测试数据');
    if (runnerId === 'latency-summary' && source.includes(',') && !source.startsWith('{') && !source.startsWith('[')) {
      return parseCsv(source);
    }
    try {
      return JSON.parse(source);
    } catch (error) {
      const jsonLines = source.split(/\r?\n/).filter(Boolean).map(line => JSON.parse(line));
      if (jsonLines.length) return jsonLines;
      throw new Error(`无法解析测试数据：${error.message}`);
    }
  }

  function normalizeRetrievalRows(input) {
    if (Array.isArray(input)) return input;
    if (Array.isArray(input.queries)) return input.queries;
    throw new Error('检索评估数据需要 queries 数组');
  }

  function runRetrieval(input, options) {
    const rows = normalizeRetrievalRows(input);
    const k = Math.max(1, Math.floor(toFiniteNumber(options?.k ?? input.k ?? 5, 'Top-K')));
    let answerable = 0;
    let hitCount = 0;
    let reciprocalSum = 0;
    let relevantTotal = 0;
    let relevantFound = 0;
    const errors = [];

    rows.forEach((row, index) => {
      const relevant = unique(row.relevantIds || row.expectedIds || row.goldIds);
      const retrieved = unique(row.retrievedIds || row.resultIds || row.ids).slice(0, k);
      if (!relevant.length) return;
      answerable += 1;
      relevantTotal += relevant.length;
      const positions = retrieved
        .map((id, position) => relevant.includes(id) ? position + 1 : null)
        .filter(Boolean);
      relevantFound += positions.length;
      if (positions.length) {
        hitCount += 1;
        reciprocalSum += 1 / positions[0];
      } else {
        errors.push({ index, queryId: row.queryId || row.id || `q-${index + 1}`, relevantIds: relevant, retrievedIds: retrieved });
      }
    });

    return {
      runner: 'retrieval-eval',
      sampleCount: rows.length,
      metrics: {
        k,
        answerable,
        recallAtK: answerable ? hitCount / answerable : null,
        mrrAtK: answerable ? reciprocalSum / answerable : null,
        relevantCoverage: relevantTotal ? relevantFound / relevantTotal : null,
        missCount: errors.length
      },
      errors: errors.slice(0, 50)
    };
  }

  function normalizeLatencyRows(input) {
    const rows = Array.isArray(input) ? input : input.samples || input.records;
    return asArray(rows, '延迟数据').map((row, index) => {
      if (typeof row === 'number' || typeof row === 'string') {
        return { latencyMs: toFiniteNumber(row, `第 ${index + 1} 条延迟`) };
      }
      const latency = row.latencyMs ?? row.durationMs ?? row.duration ?? row.ms;
      return { latencyMs: toFiniteNumber(latency, `第 ${index + 1} 条延迟`), status: row.status, ok: row.ok };
    });
  }

  function runLatency(input) {
    const rows = normalizeLatencyRows(input);
    const values = rows.map(row => row.latencyMs);
    const failed = rows.filter(row => row.ok === false || (row.status !== undefined && Number(row.status) >= 400)).length;
    const sum = values.reduce((total, value) => total + value, 0);
    return {
      runner: 'latency-summary',
      sampleCount: rows.length,
      metrics: {
        count: rows.length,
        meanMs: sum / rows.length,
        p50Ms: percentile(values, 0.5),
        p95Ms: percentile(values, 0.95),
        p99Ms: percentile(values, 0.99),
        errorRate: rows.length ? failed / rows.length : 0
      },
      errors: []
    };
  }

  function runPermission(input) {
    const rows = asArray(Array.isArray(input) ? input : input.cases || input.results, '权限校验数据');
    let leakageCount = 0;
    let checked = 0;
    const errors = [];
    rows.forEach((row, index) => {
      const allowed = new Set(unique(row.allowedIds || row.expectedIds || (row.authorized ? row.expectedReturnedIds : [])));
      const returned = unique(row.returnedIds || row.resultIds || row.ids);
      const leakedIds = returned.filter(id => !allowed.has(id));
      checked += 1;
      leakageCount += leakedIds.length;
      if (leakedIds.length) errors.push({ index, caseId: row.caseId || row.id || `case-${index + 1}`, leakedIds });
    });
    return {
      runner: 'permission-audit',
      sampleCount: rows.length,
      metrics: {
        checked,
        leakageCount,
        leakageRate: checked ? leakageCount / checked : 0,
        passed: leakageCount === 0
      },
      errors: errors.slice(0, 50)
    };
  }

  function run(runnerId, input, options) {
    if (runnerId === 'retrieval-eval') return runRetrieval(input, options);
    if (runnerId === 'latency-summary') return runLatency(input, options);
    if (runnerId === 'permission-audit') return runPermission(input, options);
    throw new Error(`未知测试运行器：${runnerId}`);
  }

  global.ZhiShuTestEngine = {
    parseText,
    percentile,
    run,
    runners: ['retrieval-eval', 'latency-summary', 'permission-audit']
  };
}(window));
