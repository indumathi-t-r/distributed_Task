// ─── What this page shows ─────────────────────────────────────────────────────
//
// Failed Tasks aggregates every task that has left the "happy path":
//   RETRY  — execution failed but retries remain; waiting for backoff to expire
//   DEAD   — exhausted all retries; pushed to the Redis dead-letter queue
//   FAILED — immediate terminal failure (no retries attempted)
//
// Filter pills let you narrow to a single status. Counts on each pill update
// as the data changes so you can see at a glance which category needs attention.
//
// The error message is truncated to one line in the table; hover the cell to
// see the full text via the browser's native `title` tooltip. Clicking the task
// name navigates to TaskDetails for the full record.

import { useState, useEffect } from 'react'
import { Link } from 'react-router-dom'
import { getAllTasks } from '../api/taskApi'
import StatusBadge from '../components/StatusBadge'

// The three statuses this page cares about.
const FAILURE_STATUSES = ['FAILED', 'RETRY', 'DEAD']

// Filter pill definitions. 'ALL' is a special sentinel that means "show everything
// in FAILURE_STATUSES" — not a real status value sent to the backend.
const FILTERS = [
  { label: 'All Failures', value: 'ALL' },
  { label: 'Retrying',     value: 'RETRY' },
  { label: 'Dead',         value: 'DEAD' },
  { label: 'Failed',       value: 'FAILED' },
]

function FailedTasks() {
  // 'allFailures' holds only the FAILED/RETRY/DEAD subset — fetched once on mount.
  // 'filter' is the currently selected pill value.
  const [allFailures, setAllFailures] = useState([])
  const [loading, setLoading]         = useState(true)
  const [error, setError]             = useState(null)
  const [filter, setFilter]           = useState('ALL')

  useEffect(() => {
    const fetchTasks = async () => {
      try {
        const data = await getAllTasks()
        // Keep only tasks that belong on this page — discard PENDING, QUEUED, etc.
        setAllFailures(data.filter(t => FAILURE_STATUSES.includes(t.status)))
      } catch {
        setError('Failed to load tasks. Is Spring Boot running on port 8080?')
      } finally {
        setLoading(false)
      }
    }
    fetchTasks()
  }, [])

  // ─── Derived: visible rows ────────────────────────────────────────────────
  //
  // Re-computed on every render from 'allFailures' and 'filter'.
  // No extra useState — this is just a calculation, not independent state.
  const visible = filter === 'ALL'
    ? allFailures
    : allFailures.filter(t => t.status === filter)

  // Count helpers for pill badges — how many tasks match each filter.
  const countFor = value =>
    value === 'ALL'
      ? allFailures.length
      : allFailures.filter(t => t.status === value).length

  const deadCount = countFor('DEAD')

  if (loading) return <div className="loading">Loading failed tasks...</div>
  if (error)   return <div className="error-box">{error}</div>

  return (
    <div>
      {/* ── Page Header ───────────────────────────────────────────────────── */}
      <div className="page-header">
        <h1 className="page-title">Failed Tasks</h1>
        {/*
          The badge colour flips to danger red when DEAD tasks exist —
          those are in the Redis DLQ and need attention.
        */}
        <span className={`page-count-badge ${deadCount > 0 ? 'page-count-badge-danger' : ''}`}>
          {deadCount > 0
            ? `${deadCount} dead — check DLQ`
            : `${allFailures.length} total`}
        </span>
      </div>

      {/* ── Explanation banner for DEAD status ────────────────────────────── */}
      {deadCount > 0 && (
        <div className="error-box" style={{ marginBottom: '1.25rem' }}>
          <strong>{deadCount} task{deadCount !== 1 ? 's' : ''} exhausted all retries</strong> and
          {' '}have been pushed to the Redis dead-letter queue (<code>task:dlq</code>).
          Inspect each task below, fix the root cause, and re-create or manually re-queue.
        </div>
      )}

      {/* ── Filter Pills ──────────────────────────────────────────────────── */}
      {/*
        Clicking a pill sets 'filter' state. React re-renders and 'visible'
        is recalculated — the table updates instantly. No API call needed.
      */}
      <div className="filter-bar">
        {FILTERS.map(f => (
          <button
            key={f.value}
            className={`filter-pill ${filter === f.value ? 'filter-pill-active' : ''}`}
            onClick={() => setFilter(f.value)}
          >
            {f.label}
            <span className="filter-pill-count">{countFor(f.value)}</span>
          </button>
        ))}
      </div>

      {/* ── Table ─────────────────────────────────────────────────────────── */}
      <div className="card">
        {visible.length === 0 ? (
          <div className="empty-state">
            <p>
              {filter === 'ALL'
                ? 'No failed tasks — everything is running cleanly.'
                : `No tasks with status ${filter}.`}
            </p>
          </div>
        ) : (
          <table className="task-table">
            <thead>
              <tr>
                <th>Task ID</th>
                <th>Task Name</th>
                <th>Status</th>
                <th>Retries</th>
                <th>Error Message</th>
                <th>Updated At</th>
              </tr>
            </thead>
            <tbody>
              {visible.map(task => (
                <tr key={task.id}>
                  {/* Truncated UUID — full ID available via title tooltip */}
                  <td>
                    <span className="task-id" title={task.id}>
                      {task.id.slice(0, 8)}…
                    </span>
                  </td>

                  {/* Task name links to the detail page */}
                  <td>
                    <Link to={`/tasks/${task.id}`} className="task-name-link">
                      {task.taskName}
                    </Link>
                  </td>

                  <td><StatusBadge status={task.status} /></td>

                  {/* "retryCount / maxRetries" — e.g. "3 / 3" means exhausted */}
                  <td>
                    <span className="retry-fraction">
                      {task.retryCount} / {task.maxRetries}
                    </span>
                  </td>

                  {/*
                    Error message is truncated to one line via .error-cell CSS.
                    The 'title' attribute shows the full text on hover.
                    When null (task never produced a message), show a muted dash.
                  */}
                  <td>
                    {task.errorMessage
                      ? (
                        <span className="error-cell" title={task.errorMessage}>
                          {task.errorMessage}
                        </span>
                      ) : (
                        <span className="text-muted">—</span>
                      )
                    }
                  </td>

                  {/*
                    updatedAt is an ISO string: "2026-06-22T10:35:00"
                    .replace('T', ' ') → "2026-06-22 10:35:00"
                    .slice(0, 19) strips any milliseconds / timezone suffix
                  */}
                  <td className="task-id">
                    {task.updatedAt?.replace('T', ' ').slice(0, 19) ?? '—'}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </div>
  )
}

export default FailedTasks
