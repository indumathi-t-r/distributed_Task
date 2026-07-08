// ─── Polling in React: how this page works ────────────────────────────────────
//
// The backend heartbeat TTL is 30 seconds, refreshed every 10 seconds.
// This page polls every 5 seconds to give a near-real-time view of worker state.
//
// WHY NOT call the API directly in the component body?
//
//   function WorkerMonitor() {
//     const data = await getWorkers()  ← WRONG — component functions must be
//     ...                                 synchronous; async isn't allowed here.
//   }
//
//   Even without async, a plain call fires on every render, which itself
//   triggers a state update → re-render → call again → infinite loop.
//
// THE PATTERN: useEffect + setInterval + useCallback
//
//   ┌─────────────────────────────────────────────────────────────────────┐
//   │                                                                     │
//   │  useCallback — memoizes fetchData so its reference is stable.       │
//   │                                                                     │
//   │     Without memoization, React creates a NEW function object on     │
//   │     every render. If that new reference goes into useEffect's       │
//   │     dependency array, the effect re-runs → fetchData fires →        │
//   │     setState → re-render → new function → infinite loop.            │
//   │                                                                     │
//   │     useCallback(fn, []) says: "create this function ONCE, reuse     │
//   │     the same reference forever." The stable reference breaks the    │
//   │     loop.                                                            │
//   │                                                                     │
//   │  useEffect — runs AFTER the component renders for the first time.   │
//   │                                                                     │
//   │     1. fetchData()                → immediate first load             │
//   │     2. setInterval(fetchData, 5s) → schedule repeat calls           │
//   │     3. return () => clearInterval → cleanup when page is left       │
//   │                                                                     │
//   │  The cleanup function (the return value) runs when the component    │
//   │  UNMOUNTS — i.e., the user navigates to another page. Without it,   │
//   │  the interval keeps firing in the background, making API calls to   │
//   │  a component that no longer exists (React warns about this).        │
//   │                                                                     │
//   └─────────────────────────────────────────────────────────────────────┘
//
// WHY Promise.all for two API calls?
//
//   We need workers AND tasks on every poll:
//     - workers → who is alive and what task ID they're processing
//     - tasks   → lookup table from task ID → task name / details
//
//   Sequential:  getWorkers() then getAllTasks() = 2 round trips in series
//   Parallel:    Promise.all([getWorkers(), getAllTasks()]) = same 2 round trips
//                but they fire simultaneously — total wait = max(A, B) not A+B.
//
//   For two calls to localhost:8080 this saves ~10–50ms. In production against
//   remote APIs the saving is much larger.
//
// OFFLINE tracking:
//
//   The backend only returns LIVE workers (Redis TTL removes crashed ones).
//   To show OFFLINE workers we use a "merge" pattern:
//     - Keep all previously seen workers in state
//     - On each poll, compare with the fresh API response
//     - Workers missing from the fresh list: mark isOnline = false
//     - Workers in both: update their data, mark isOnline = true
//     - New workers not seen before: add with isOnline = true
//
//   This gives persistent OFFLINE visibility until the page is refreshed.

import { useState, useEffect, useCallback } from 'react'
import { Link } from 'react-router-dom'
import { getWorkers, getAllTasks } from '../api/taskApi'

const AUTO_REFRESH_MS = 5000

// ─── Merge helper (pure function, defined outside the component) ──────────────
//
// Defined outside WorkerMonitor so it's not re-created on every render.
// It's a plain function (not a hook) — no need for useCallback.
//
// prev  = the workers array currently in state (may include OFFLINE entries)
// fresh = the array just returned by the API (only live workers)
//
// Returns a new array that:
//   - Updates existing workers with fresh data and marks them ONLINE
//   - Marks previously-seen workers not in fresh as OFFLINE (preserving last data)
//   - Appends workers we haven't seen before
function mergeWorkers(prev, fresh) {
  // Map for O(1) lookup: workerId → fresh worker object
  const freshById = new Map(fresh.map(w => [w.workerId, w]))

  // Update previously known workers
  const updated = prev.map(p => {
    const f = freshById.get(p.workerId)
    if (f) {
      // Worker still alive — update ALL fields from the fresh heartbeat
      return { ...f, isOnline: true }
    }
    // Worker disappeared from API — heartbeat TTL expired, worker is gone
    return { ...p, isOnline: false }
  })

  // Append brand-new workers (not in prev at all)
  const prevIds = new Set(prev.map(p => p.workerId))
  fresh.forEach(f => {
    if (!prevIds.has(f.workerId)) {
      updated.push({ ...f, isOnline: true })
    }
  })

  return updated
}

// ─── WorkerCard ───────────────────────────────────────────────────────────────
//
// Defined OUTSIDE WorkerMonitor — this is important.
// If defined inside, React creates a brand-new component type on every render
// of WorkerMonitor, causing React to unmount and remount every card each time
// (it thinks it's a different component). Defining outside makes it stable.
//
// Props:
//   worker  — the merged worker object (includes isOnline field we added)
//   taskMap — plain object: { taskId: fullTaskObject }
function WorkerCard({ worker, taskMap }) {
  // Look up the task object using the worker's currentTaskId.
  // If currentTaskId is null (IDLE worker) or not found, task is undefined → show "—"
  const task = worker.currentTaskId ? taskMap[worker.currentTaskId] : null

  // Truncate UUIDs for display. Full value shown in browser's title tooltip.
  const shortId = id => id ? `${id.slice(0, 8)}…` : null

  // ── Status dot class ────────────────────────────────────────────────────────
  // Three visual states:
  //   OFFLINE       → red dot, no animation (worker dead)
  //   ONLINE + BUSY → green pulsing dot (actively executing)
  //   ONLINE + IDLE → gray dot (alive but waiting for work)
  let dotClass
  if (!worker.isOnline)                          dotClass = 'status-dot-offline'
  else if (worker.workerStatus === 'BUSY')       dotClass = 'status-dot-active'
  else                                           dotClass = 'status-dot-idle'

  // Human-readable status label shown in the card
  const statusLabel = !worker.isOnline   ? 'OFFLINE'
    : worker.workerStatus === 'BUSY'     ? 'BUSY'
    :                                      'IDLE'

  const statusColor = !worker.isOnline   ? '#ef4444'
    : worker.workerStatus === 'BUSY'     ? '#5b21b6'
    :                                      '#166534'

  // Format the ISO timestamp from Redis: "2026-06-23T10:05:02.123" → "2026-06-23 10:05:02"
  const lastSeenStr = worker.lastSeen
    ? worker.lastSeen.replace('T', ' ').slice(0, 19)
    : '—'

  return (
    // Fade offline cards slightly so ONLINE workers stand out visually
    <div className="worker-card" style={{ opacity: worker.isOnline ? 1 : 0.6 }}>

      {/* ── Card header: truncated worker ID + status dot ─────────────────── */}
      <div className="worker-header">
        {/*
          Show "worker-a1b2c3d4…" rather than the raw UUID.
          The full UUID is in the title attribute (shown on hover in browser).
        */}
        <span className="worker-name" title={worker.workerId}>
          worker-{shortId(worker.workerId)}
        </span>
        {/*
          The dot is 10×10px, colored and optionally animated via CSS class.
          title gives the same info as the text label — accessible on hover.
        */}
        <span className={`status-dot ${dotClass}`} title={statusLabel} />
      </div>

      {/* ── Stats grid: 2-column layout ───────────────────────────────────── */}
      <div className="worker-stats">

        {/* Row 1, col 1: online/offline/busy status */}
        <div>
          <div className="worker-stat-label">Status</div>
          <div className="worker-stat-value" style={{ color: statusColor, fontWeight: 700 }}>
            {statusLabel}
          </div>
        </div>

        {/* Row 1, col 2: last heartbeat time */}
        <div>
          <div className="worker-stat-label">Last Seen</div>
          <div className="worker-stat-value" style={{ fontSize: '0.78rem', lineHeight: 1.4 }}>
            {lastSeenStr}
            {!worker.isOnline && (
              <span style={{ display: 'block', color: '#ef4444', fontSize: '0.72rem' }}>
                offline
              </span>
            )}
          </div>
        </div>

        {/* Row 2: current task name — spans both columns */}
        <div style={{ gridColumn: '1 / -1' }}>
          <div className="worker-stat-label">Current Task</div>
          <div className="worker-stat-value">
            {task ? (
              // Link to the TaskDetails page for the task being executed
              <Link to={`/tasks/${task.id}`} className="task-name-link">
                {task.taskName}
              </Link>
            ) : (
              <span style={{ color: 'var(--gray-400)' }}>—</span>
            )}
          </div>
        </div>

        {/* Row 3: task ID — only shown when a task is active */}
        {worker.currentTaskId && (
          <div style={{ gridColumn: '1 / -1' }}>
            <div className="worker-stat-label">Task ID</div>
            {/*
              task-id class applies monospace + gray color (defined in index.css).
              title shows the full UUID on hover.
            */}
            <div className="task-id" title={worker.currentTaskId}>
              {shortId(worker.currentTaskId)}
            </div>
          </div>
        )}

      </div>
    </div>
  )
}

// ─── WorkerMonitor (main page component) ─────────────────────────────────────
function WorkerMonitor() {
  // workers — merged list of all ever-seen workers, each with an `isOnline` field
  // taskMap — plain object { taskId: fullTask } built from getAllTasks(), used for name lookup
  const [workers, setWorkers]         = useState([])
  const [taskMap, setTaskMap]         = useState({})
  const [loading, setLoading]         = useState(true)
  const [error, setError]             = useState(null)
  const [lastRefreshed, setLastRefreshed] = useState(null)

  // ─── fetchData: memoized with useCallback ──────────────────────────────────
  //
  // [] dependency array → stable reference, created once at component mount.
  // Both API calls fire in parallel via Promise.all.
  //
  // setWorkers receives a function (prev => ...) instead of a value.
  // This is the "functional update" form of setState — it guarantees we get the
  // LATEST prev value even if multiple calls overlap (stale closure prevention).
  const fetchData = useCallback(async () => {
    try {
      // Fire both requests simultaneously — wait for both before updating state.
      // Promise.all rejects if EITHER call fails, so one error covers both.
      const [freshWorkers, allTasks] = await Promise.all([
        getWorkers(),
        getAllTasks(),
      ])

      // Merge fresh heartbeat data with previously-known workers
      setWorkers(prev => mergeWorkers(prev, freshWorkers))

      // Build lookup: taskId → full task object (used by WorkerCard for task name)
      const map = {}
      allTasks.forEach(t => { map[t.id] = t })
      setTaskMap(map)

      setLastRefreshed(new Date())
      setError(null)
    } catch {
      setError('Cannot reach backend — is Spring Boot running on port 8080?')
    } finally {
      setLoading(false)
    }
  }, []) // no external deps → create once

  // ─── useEffect: schedule the polling loop ──────────────────────────────────
  useEffect(() => {
    fetchData()                                        // 1. immediate first load
    const id = setInterval(fetchData, AUTO_REFRESH_MS) // 2. repeat every 5s
    return () => clearInterval(id)                     // 3. stop when page is left
  }, [fetchData]) // re-runs only if fetchData reference changes (never, with useCallback [])

  // ─── Derived counts ────────────────────────────────────────────────────────
  const onlineCount = workers.filter(w => w.isOnline).length
  const busyCount   = workers.filter(w => w.isOnline && w.workerStatus === 'BUSY').length
  const idleCount   = workers.filter(w => w.isOnline && w.workerStatus === 'IDLE').length

  if (loading) return <div className="loading">Connecting to workers...</div>

  return (
    <div>
      {/* ── Header ────────────────────────────────────────────────────────── */}
      <div className="page-header">
        <h1 className="page-title">Worker Monitor</h1>
        <button className="btn btn-secondary" onClick={fetchData}>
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

      {error && <div className="error-box">{error}</div>}

      {/* ── Summary counts ────────────────────────────────────────────────── */}
      {/*
        stats-grid (from index.css) uses auto-fit minmax(160px, 1fr) so these
        three cards sit in one row on any screen wider than ~500px.
      */}
      <div className="stats-grid" style={{ marginBottom: '1.5rem' }}>
        <div className="stat-card">
          <div className="stat-label">Online</div>
          <div className="stat-value" style={{ color: onlineCount > 0 ? '#166534' : undefined }}>
            {onlineCount}
          </div>
        </div>
        <div className="stat-card">
          <div className="stat-label">Busy</div>
          <div className="stat-value" style={{ color: busyCount > 0 ? '#5b21b6' : undefined }}>
            {busyCount}
          </div>
        </div>
        <div className="stat-card">
          <div className="stat-label">Idle</div>
          <div className="stat-value" style={{ color: idleCount > 0 ? '#166534' : undefined }}>
            {idleCount}
          </div>
        </div>
      </div>

      {/* ── Worker cards ──────────────────────────────────────────────────── */}
      {workers.length === 0 ? (
        <div className="card">
          <div className="empty-state">
            <p>No workers detected.</p>
            <p style={{ fontSize: '0.82rem', marginTop: '0.5rem' }}>
              The Spring Boot app registers its worker within 10 seconds of startup.
              Check that the backend is running on port 8080.
            </p>
          </div>
        </div>
      ) : (
        <>
          {/*
            worker-grid (index.css): repeat(auto-fit, minmax(280px, 1fr))
            Cards reflow automatically — 3 per row on wide screens, 1 on mobile.
          */}
          <div className="worker-grid">
            {workers.map(worker => (
              <WorkerCard
                key={worker.workerId}
                worker={worker}
                taskMap={taskMap}
              />
            ))}
          </div>

          {/* Explain the OFFLINE state to the user */}
          {workers.some(w => !w.isOnline) && (
            <p style={{
              marginTop: '1rem',
              fontSize: '0.8rem',
              color: 'var(--gray-400)',
            }}>
              Offline workers are shown until you leave this page. They disappeared
              because their heartbeat TTL (30s) expired — the JVM likely crashed or stopped.
            </p>
          )}
        </>
      )}
    </div>
  )
}

export default WorkerMonitor
