// ─── What this page does ─────────────────────────────────────────────────────
//
// SystemMetrics is a single place to see the health of the entire system:
//   task counts from MySQL  (getAllTasks)
//   worker liveness from Redis heartbeats  (getWorkers)
//   leader election state from Redis  (getLeaderStatus)
//
// All three API calls fire in parallel via Promise.all — the page waits for
// all of them before showing anything, so the numbers are always consistent
// with the same snapshot in time.
//
// ─── Polling recap ────────────────────────────────────────────────────────────
//
// The pattern is identical to QueueMonitor and WorkerMonitor:
//
//   useCallback(fn, [])      → stable function reference (prevents infinite loop)
//   useEffect(() => {        → runs after first render
//     fetchMetrics()         →   immediate first fetch
//     setInterval(...)       →   schedule repeats
//     return () => clearInterval  → cleanup on navigate-away
//   }, [fetchMetrics])
//
// See WorkerMonitor.jsx for the detailed explanation of WHY each piece is needed.

import { useState, useEffect, useCallback } from 'react'
import { getAllTasks, getWorkers, getLeaderStatus } from '../api/taskApi'

const AUTO_REFRESH_MS = 5000

// ─── MetricCard ───────────────────────────────────────────────────────────────
//
// Thin wrapper around stat-card markup so the page JSX stays readable.
// props:
//   label  — small uppercase label above the value
//   value  — the big number or string
//   color  — optional text color for the value when non-zero
//   sub    — optional tiny note below the value (uses .stat-sub)
//
// Defined OUTSIDE SystemMetrics so React doesn't recreate the component
// type on every render (which would cause unnecessary unmount/remount).
function MetricCard({ label, value, color, sub }) {
  return (
    <div className="stat-card">
      <div className="stat-label">{label}</div>
      <div className="stat-value" style={color ? { color } : undefined}>
        {value}
      </div>
      {sub && <div className="stat-sub">{sub}</div>}
    </div>
  )
}

// ─── SystemMetrics ────────────────────────────────────────────────────────────
function SystemMetrics() {
  // All derived metrics are computed together and stored as one object.
  // Storing them separately (7 useState calls) would risk rendering with
  // partially-updated state when multiple setters fire.
  const [metrics, setMetrics]             = useState(null)
  const [loading, setLoading]             = useState(true)
  const [error, setError]                 = useState(null)
  const [lastRefreshed, setLastRefreshed] = useState(null)

  const fetchMetrics = useCallback(async () => {
    try {
      // Fire all three requests simultaneously.
      // Promise.all resolves when ALL three finish. If any one rejects,
      // the catch block runs and we show the error banner.
      const [tasks, workers, leader] = await Promise.all([
        getAllTasks(),
        getWorkers(),
        getLeaderStatus(),
      ])

      // ── Task counts (derived from the full task list) ──────────────────────
      const total   = tasks.length
      const success = tasks.filter(t => t.status === 'SUCCESS').length
      const failed  = tasks.filter(t => t.status === 'FAILED').length
      const dead    = tasks.filter(t => t.status === 'DEAD').length
      const retry   = tasks.filter(t => t.status === 'RETRY').length
      const queued  = tasks.filter(t => t.status === 'QUEUED').length
      const running = tasks.filter(t => t.status === 'RUNNING').length

      // "Terminal" tasks are those with a final outcome: SUCCESS, FAILED, or DEAD.
      // RETRY tasks haven't finished yet — they're still in the retry backoff cycle.
      // We use terminal (not total) as the denominator so in-progress tasks don't
      // artificially deflate the success rate.
      const terminal    = success + failed + dead
      const successRate = terminal > 0
        ? Math.round((success / terminal) * 100)
        : null  // null = "not enough data" → we'll show "—"

      // ── Worker counts ──────────────────────────────────────────────────────
      // getWorkers() only returns workers with a live Redis heartbeat key.
      // All returned workers are "active" (alive). Offline workers have no entry.
      const activeWorkers = workers.length
      const busyWorkers   = workers.filter(w => w.workerStatus === 'BUSY').length
      const idleWorkers   = workers.filter(w => w.workerStatus === 'IDLE').length

      setMetrics({ total, success, failed, dead, retry, queued, running,
                   terminal, successRate, activeWorkers, busyWorkers, idleWorkers, leader })
      setLastRefreshed(new Date())
      setError(null)
    } catch {
      setError('Cannot reach backend — is Spring Boot running on port 8080?')
    } finally {
      setLoading(false)
    }
  }, [])   // no external deps — create fetchMetrics once at mount

  useEffect(() => {
    fetchMetrics()
    const id = setInterval(fetchMetrics, AUTO_REFRESH_MS)
    return () => clearInterval(id)
  }, [fetchMetrics])

  if (loading) return <div className="loading">Loading system metrics...</div>

  // After the first successful load, metrics is set. On errors after that,
  // we keep the last good metrics visible and show the error banner on top.
  return (
    <div>
      {/* ── Header ────────────────────────────────────────────────────────── */}
      <div className="page-header">
        <h1 className="page-title">System Metrics</h1>
        <button className="btn btn-secondary" onClick={fetchMetrics}>
          Refresh Now
        </button>
      </div>

      {/* ── Live indicator ────────────────────────────────────────────────── */}
      <div className="refresh-bar">
        <span className="refresh-dot" />
        <span>
          Auto-refreshing every {AUTO_REFRESH_MS / 1000}s
          {lastRefreshed && ` — last updated ${lastRefreshed.toLocaleTimeString()}`}
        </span>
      </div>

      {error && <div className="error-box" style={{ marginBottom: '1.5rem' }}>{error}</div>}

      {/* Only render metric cards after the first successful fetch */}
      {metrics && (
        <>
          {/* ── Section label ─────────────────────────────────────────────── */}
          <div className="section-title" style={{ marginBottom: '0.75rem' }}>Tasks</div>

          {/* ── Task metric cards ──────────────────────────────────────────── */}
          {/*
            stats-grid uses CSS auto-fit with minmax(160px, 1fr).
            These 7 cards fit in two rows on a ~1100px screen:
              Row 1: Total | Success | Failed | Dead | Queue | Workers | Rate
            They reflow to 1 column on mobile.
          */}
          <div className="stats-grid" style={{ marginBottom: '2rem' }}>

            <MetricCard label="Total Tasks" value={metrics.total} />

            <MetricCard
              label="Success"
              value={metrics.success}
              color={metrics.success > 0 ? '#166534' : undefined}
            />

            <MetricCard
              label="Failed"
              value={metrics.failed}
              color={metrics.failed > 0 ? '#991b1b' : undefined}
            />

            {/*
              Dead = exhausted all retries → pushed to Redis dead-letter queue.
              Dark color signals this needs operator attention.
            */}
            <MetricCard
              label="Dead (DLQ)"
              value={metrics.dead}
              color={metrics.dead > 0 ? '#7f1d1d' : undefined}
            />

            {/*
              Queue size = tasks currently in QUEUED state in MySQL.
              Approximates the Redis queue depth — tasks are set to QUEUED the
              moment the scheduler pushes their ID into Redis.
            */}
            <MetricCard
              label="Queue Size"
              value={metrics.queued}
              color={metrics.queued > 0 ? '#1e40af' : undefined}
              sub={metrics.running > 0 ? `${metrics.running} running` : undefined}
            />

            {/*
              Active workers = workers with a live Redis heartbeat key.
              The sub-line breaks down busy vs idle.
            */}
            <MetricCard
              label="Active Workers"
              value={metrics.activeWorkers}
              color={metrics.activeWorkers > 0 ? '#166534' : undefined}
              sub={
                metrics.activeWorkers > 0
                  ? `${metrics.busyWorkers} busy · ${metrics.idleWorkers} idle`
                  : 'no workers online'
              }
            />

            {/*
              Success rate = SUCCESS / (SUCCESS + FAILED + DEAD) × 100
              Uses terminal tasks as denominator — excludes RETRY (still in-flight)
              and PENDING/QUEUED/RUNNING (not yet decided).

              Color coding:
                ≥ 90%  → green  (healthy)
                70-89% → amber  (degraded)
                < 70%  → red    (critical)
            */}
            <MetricCard
              label="Success Rate"
              value={metrics.successRate !== null ? `${metrics.successRate}%` : '—'}
              color={
                metrics.successRate === null        ? undefined
                : metrics.successRate >= 90         ? '#166534'
                : metrics.successRate >= 70         ? '#92400e'
                :                                     '#991b1b'
              }
              sub={
                metrics.terminal > 0
                  ? `${metrics.terminal} completed`
                  : 'no completed tasks yet'
              }
            />

          </div>

          {/* ── Section label ─────────────────────────────────────────────── */}
          <div className="section-title" style={{ marginBottom: '0.75rem' }}>
            Infrastructure
          </div>

          {/* ── Leader card ────────────────────────────────────────────────── */}
          {/*
            Two-column grid — leader info on the left, retry summary on right.
            Uses monitor-two-col (defined in index.css) which collapses to 1 col
            on narrow screens.
          */}
          <div className="monitor-two-col">

            <div className="card">
              {/* Section header inside the card */}
              <div style={{
                fontSize: '0.8rem',
                fontWeight: 700,
                textTransform: 'uppercase',
                letterSpacing: '0.06em',
                color: 'var(--gray-400)',
                marginBottom: '1rem',
              }}>
                Leader Scheduler
              </div>

              {/*
                detail-grid / detail-field / detail-label / detail-value
                are the same CSS classes used by TaskDetails for labeled rows.
              */}
              <div className="detail-grid">

                {/* Leader ID — who holds the scheduler:leader key in Redis */}
                <div className="detail-field">
                  <span className="detail-label">Leader ID</span>
                  <span
                    className="detail-value mono"
                    title={metrics.leader?.leaderId ?? ''}
                    style={{ display: 'flex', alignItems: 'center', gap: '0.4rem' }}
                  >
                    {metrics.leader?.leaderId
                      ? metrics.leader.leaderId.slice(0, 8) + '…'
                      : <span style={{ color: 'var(--gray-400)' }}>no leader</span>
                    }
                    {/*
                      "YOU" badge appears when this instance is the current leader.
                      In a single-instance dev setup this is always true.
                      In a multi-instance setup only one instance shows this badge.
                    */}
                    {metrics.leader?.isLeader && (
                      <span style={{
                        fontSize: '0.68rem',
                        fontWeight: 700,
                        background: '#dcfce7',
                        color: '#166534',
                        borderRadius: '4px',
                        padding: '0.1rem 0.4rem',
                        letterSpacing: '0.04em',
                      }}>
                        YOU
                      </span>
                    )}
                  </span>
                </div>

                {/* TTL — how many seconds remain before leadership must be renewed */}
                <div className="detail-field">
                  <span className="detail-label">TTL Remaining</span>
                  <span className="detail-value">
                    {metrics.leader?.leaderTtlSeconds != null
                      ? `${metrics.leader.leaderTtlSeconds}s`
                      : <span style={{ color: 'var(--gray-400)' }}>—</span>
                    }
                  </span>
                </div>

                {/* This instance's own scheduler ID — constant for this JVM's lifetime */}
                <div className="detail-field" style={{ gridColumn: '1 / -1' }}>
                  <span className="detail-label">This Scheduler ID</span>
                  <span
                    className="detail-value mono"
                    title={metrics.leader?.schedulerId ?? ''}
                  >
                    {metrics.leader?.schedulerId
                      ? metrics.leader.schedulerId.slice(0, 8) + '…'
                      : '—'
                    }
                  </span>
                </div>

              </div>
            </div>

            {/* ── Retry / failure breakdown ─────────────────────────────────── */}
            <div className="card">
              <div style={{
                fontSize: '0.8rem',
                fontWeight: 700,
                textTransform: 'uppercase',
                letterSpacing: '0.06em',
                color: 'var(--gray-400)',
                marginBottom: '1rem',
              }}>
                Failure Breakdown
              </div>

              <div className="detail-grid">

                <div className="detail-field">
                  <span className="detail-label">Retrying</span>
                  <span className="detail-value" style={{ color: metrics.retry > 0 ? '#92400e' : undefined }}>
                    {metrics.retry}
                  </span>
                </div>

                <div className="detail-field">
                  <span className="detail-label">Dead</span>
                  <span className="detail-value" style={{ color: metrics.dead > 0 ? '#7f1d1d' : undefined }}>
                    {metrics.dead}
                  </span>
                </div>

                <div className="detail-field">
                  <span className="detail-label">Failed (terminal)</span>
                  <span className="detail-value" style={{ color: metrics.failed > 0 ? '#991b1b' : undefined }}>
                    {metrics.failed}
                  </span>
                </div>

                <div className="detail-field">
                  <span className="detail-label">Total Failures</span>
                  <span className="detail-value">
                    {metrics.retry + metrics.dead + metrics.failed}
                  </span>
                </div>

              </div>
            </div>

          </div>
        </>
      )}
    </div>
  )
}

export default SystemMetrics
