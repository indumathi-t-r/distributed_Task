// ─── New hook introduced here: useCallback ───────────────────────────────────
//
// useCallback(fn, deps) returns a memoized version of a function.
// "Memoized" means: React caches the function and only creates a new reference
// when the values in deps change.
//
// WHY WE NEED IT HERE:
//   We want fetchTasks to appear in useEffect's dependency array so ESLint
//   doesn't warn about a missing dependency. But if fetchTasks is defined
//   inside the component WITHOUT useCallback, React creates a brand-new
//   function object on every render. A new function reference in deps triggers
//   useEffect again → fetchTasks runs → setTasks → re-render → new function →
//   infinite loop.
//
//   useCallback with [] means: "create this function once at mount and reuse it."
//   The function reference is stable → useEffect only runs once → no loop.
//   A bonus: the same stable function is used by both useEffect AND the
//   Refresh button's onClick — one definition, two uses.
import { useState, useEffect, useCallback } from 'react'
import { Link } from 'react-router-dom'
import { getAllTasks } from '../api/taskApi'
import StatusBadge from '../components/StatusBadge'

const AUTO_REFRESH_MS = 5000

function QueueMonitor() {
  const [tasks, setTasks]           = useState([])
  const [loading, setLoading]       = useState(true)
  const [error, setError]           = useState(null)
  const [lastRefreshed, setLastRefreshed] = useState(null)

  // useCallback ensures fetchTasks has a stable identity across renders.
  // The empty [] means it has no external dependencies — create it once.
  const fetchTasks = useCallback(async () => {
    try {
      const data = await getAllTasks()
      setTasks(data)
      setLastRefreshed(new Date())
      setError(null)
    } catch {
      setError('Cannot reach backend — is Spring Boot running on port 8080?')
    } finally {
      setLoading(false)
    }
  }, [])

  useEffect(() => {
    fetchTasks()

    // setInterval calls fetchTasks every AUTO_REFRESH_MS milliseconds.
    // This is what makes the page feel "live" — you can watch PENDING flip to
    // QUEUED to RUNNING to SUCCESS without manually refreshing the browser.
    const interval = setInterval(fetchTasks, AUTO_REFRESH_MS)

    // ─── Cleanup function ─────────────────────────────────────────────────
    // The function returned from useEffect is called when:
    //   1. The component unmounts (user navigates away)
    //   2. The effect re-runs (deps changed)
    //
    // clearInterval(interval) stops the timer when you leave this page.
    // Without this cleanup, the interval keeps firing even after the component
    // is gone — calling setTasks on an unmounted component → React warning,
    // and wasted API calls in the background.
    return () => clearInterval(interval)
  }, [fetchTasks])

  // ─── Counts derived from the task array ──────────────────────────────────
  // Computed fresh on every render — no useState needed, just calculations.
  const counts = {
    PENDING:   tasks.filter(t => t.status === 'PENDING').length,
    QUEUED:    tasks.filter(t => t.status === 'QUEUED').length,
    RUNNING:   tasks.filter(t => t.status === 'RUNNING').length,
    SUCCESS:   tasks.filter(t => t.status === 'SUCCESS').length,
    FAILED:    tasks.filter(t => t.status === 'FAILED').length,
    CANCELLED: tasks.filter(t => t.status === 'CANCELLED').length,
  }

  const finished  = counts.SUCCESS + counts.FAILED
  const successPct = finished > 0 ? Math.round((counts.SUCCESS / finished) * 100) : 0
  const failedPct  = finished > 0 ? 100 - successPct : 0

  // Tasks currently in-flight — shown in the live table below the pipeline
  const queuedTasks  = tasks.filter(t => t.status === 'QUEUED')
  const runningTasks = tasks.filter(t => t.status === 'RUNNING')

  if (loading) return <div className="loading">Connecting to queue...</div>

  return (
    <div>
      {/* ── Header ────────────────────────────────────────────────────────── */}
      <div className="page-header">
        <h1 className="page-title">Queue Monitor</h1>
        <button className="btn btn-secondary" onClick={fetchTasks}>
          Refresh Now
        </button>
      </div>

      {/* ── Live indicator ────────────────────────────────────────────────── */}
      {/* Pulsing green dot + last refresh timestamp — shows the page is live */}
      <div className="refresh-bar">
        <span className="refresh-dot" />
        <span>
          Auto-refreshing every {AUTO_REFRESH_MS / 1000}s
          {lastRefreshed && ` — last updated ${lastRefreshed.toLocaleTimeString()}`}
        </span>
      </div>

      {error && <div className="error-box">{error}</div>}

      {/* ── Pipeline visualization ────────────────────────────────────────── */}
      {/*
        This row visually represents the task lifecycle.
        Each box shows the count of tasks currently in that state.
        The counts update automatically every 5 seconds — you can watch
        tasks move through the pipeline in real time.
      */}
      <div className="pipeline">
        <div className="pipeline-step pipeline-step-pending">
          <div className="pipeline-count" style={{ color: '#374151' }}>
            {counts.PENDING}
          </div>
          <div className="pipeline-label">Pending</div>
        </div>

        <span className="pipeline-arrow">→</span>

        <div className="pipeline-step pipeline-step-queued">
          <div className="pipeline-count" style={{ color: '#1e40af' }}>
            {counts.QUEUED}
          </div>
          <div className="pipeline-label">Queued</div>
        </div>

        <span className="pipeline-arrow">→</span>

        <div className="pipeline-step pipeline-step-running">
          <div className="pipeline-count" style={{ color: '#5b21b6' }}>
            {counts.RUNNING}
          </div>
          <div className="pipeline-label">Running</div>
        </div>

        <span className="pipeline-arrow">→</span>

        <div className="pipeline-step pipeline-step-success">
          <div className="pipeline-count" style={{ color: '#166534' }}>
            {counts.SUCCESS}
          </div>
          <div className="pipeline-label">Success</div>
        </div>

        {/* FAILED sits beside SUCCESS — both are terminal states */}
        <div className="pipeline-step pipeline-step-failed">
          <div className="pipeline-count" style={{ color: '#991b1b' }}>
            {counts.FAILED}
          </div>
          <div className="pipeline-label">Failed</div>
        </div>
      </div>

      {/* ── Outcome Rate ─────────────────────────────────────────────────── */}
      {finished > 0 && (
        <div className="card" style={{ marginBottom: '1.5rem' }}>
          <div className="section-title">Outcome Rate ({finished} finished)</div>
          <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: '0.8rem', marginBottom: '0.35rem' }}>
            <span style={{ color: '#166534', fontWeight: 600 }}>
              {successPct}% Success ({counts.SUCCESS})
            </span>
            <span style={{ color: '#991b1b', fontWeight: 600 }}>
              {failedPct}% Failed ({counts.FAILED})
            </span>
          </div>
          {/* Two layered bars side-by-side using flex */}
          <div style={{ display: 'flex', gap: '2px', height: '10px' }}>
            {counts.SUCCESS > 0 && (
              <div
                className="progress-fill progress-fill-success"
                style={{ flex: counts.SUCCESS, borderRadius: counts.FAILED === 0 ? '999px' : '999px 0 0 999px' }}
              />
            )}
            {counts.FAILED > 0 && (
              <div
                className="progress-fill progress-fill-failed"
                style={{ flex: counts.FAILED, borderRadius: counts.SUCCESS === 0 ? '999px' : '0 999px 999px 0' }}
              />
            )}
          </div>
        </div>
      )}

      {/* ── Live In-Flight Tasks ──────────────────────────────────────────── */}
      <div className="monitor-two-col">

        {/* Currently QUEUED — waiting in Redis for a worker to pop them */}
        <div className="card">
          <div className="section-title">
            In Redis Queue
            <span style={{
              marginLeft: '0.5rem',
              background: '#dbeafe',
              color: '#1e40af',
              borderRadius: '999px',
              padding: '0.1rem 0.5rem',
              fontSize: '0.75rem',
              fontWeight: 700,
            }}>
              {counts.QUEUED}
            </span>
          </div>

          {queuedTasks.length === 0 ? (
            <div style={{ color: 'var(--gray-400)', fontSize: '0.875rem', padding: '0.5rem 0' }}>
              Queue is empty — no tasks waiting for a worker.
            </div>
          ) : (
            <table className="task-table">
              <thead>
                <tr>
                  <th>Task Name</th>
                  <th>Type</th>
                </tr>
              </thead>
              <tbody>
                {queuedTasks.map(task => (
                  <tr key={task.id}>
                    <td>
                      <Link to={`/tasks/${task.id}`} className="task-name-link">
                        {task.taskName}
                      </Link>
                    </td>
                    <td>{task.taskType}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>

        {/* Currently RUNNING — worker has picked them up */}
        <div className="card">
          <div className="section-title">
            Currently Running
            <span style={{
              marginLeft: '0.5rem',
              background: '#ede9fe',
              color: '#5b21b6',
              borderRadius: '999px',
              padding: '0.1rem 0.5rem',
              fontSize: '0.75rem',
              fontWeight: 700,
            }}>
              {counts.RUNNING}
            </span>
          </div>

          {runningTasks.length === 0 ? (
            <div style={{ color: 'var(--gray-400)', fontSize: '0.875rem', padding: '0.5rem 0' }}>
              No tasks running right now.
            </div>
          ) : (
            <table className="task-table">
              <thead>
                <tr>
                  <th>Task Name</th>
                  <th>Type</th>
                </tr>
              </thead>
              <tbody>
                {runningTasks.map(task => (
                  <tr key={task.id}>
                    <td>
                      <Link to={`/tasks/${task.id}`} className="task-name-link">
                        {task.taskName}
                      </Link>
                    </td>
                    <td>{task.taskType}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      </div>

      {/* ── Total summary ─────────────────────────────────────────────────── */}
      <div style={{ marginTop: '1.5rem', fontSize: '0.82rem', color: 'var(--gray-400)', textAlign: 'right' }}>
        {tasks.length} total tasks in database
        {counts.CANCELLED > 0 && ` · ${counts.CANCELLED} cancelled`}
      </div>
    </div>
  )
}

export default QueueMonitor
