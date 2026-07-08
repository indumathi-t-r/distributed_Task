import { useState, useEffect } from 'react'
// useParams — reads URL path variables. For route "/tasks/:id", useParams() gives { id: "abc-123" }
// useLocation — reads the current URL's location object, including state passed via navigate()
// useNavigate — programmatic navigation (go back, go to another page)
import { useParams, useLocation, useNavigate, Link } from 'react-router-dom'
import { getTaskById, cancelTask } from '../api/taskApi'
import StatusBadge from '../components/StatusBadge'

function TaskDetails() {
  // ─── useParams ────────────────────────────────────────────────────────────
  //
  // When the URL is /tasks/550e8400-e29b-41d4-a716-446655440000,
  // useParams() returns: { id: '550e8400-e29b-41d4-a716-446655440000' }
  // This ID comes from the route definition:  path="/tasks/:id"  in App.jsx.
  const { id } = useParams()

  // ─── useLocation ──────────────────────────────────────────────────────────
  //
  // useLocation() returns the current location object.
  // location.state holds data passed via navigate('/tasks/id', { state: { success: true } })
  // in CreateTask.jsx. We use this to show a "Task created!" banner right after creation.
  const location  = useLocation()
  const navigate  = useNavigate()

  const [task, setTask]         = useState(null)
  const [loading, setLoading]   = useState(true)
  const [error, setError]       = useState(null)
  const [cancelling, setCancelling] = useState(false)
  const [cancelError, setCancelError] = useState(null)

  // Show success banner if navigated here right after creating the task
  const justCreated = location.state?.success === true

  // ─── Fetch Task on Mount ──────────────────────────────────────────────────
  //
  // [id] in the dependency array means: re-run this effect whenever `id` changes.
  // This handles the edge case where the user navigates directly from one task
  // detail page to another — the URL changes, `id` changes, effect re-runs.
  useEffect(() => {
    const fetchTask = async () => {
      try {
        const data = await getTaskById(id)
        setTask(data)
      } catch (err) {
        if (err.response?.status === 404) {
          setError(`Task "${id}" not found.`)
        } else {
          setError('Failed to load task details.')
        }
      } finally {
        setLoading(false)
      }
    }
    fetchTask()
  }, [id])

  // ─── Cancel Handler ───────────────────────────────────────────────────────
  const handleCancel = async () => {
    // window.confirm() shows a native browser confirmation dialog.
    // Returns true if the user clicked OK, false if they clicked Cancel.
    const confirmed = window.confirm(
      `Cancel task "${task.taskName}"? This cannot be undone.`
    )
    if (!confirmed) return

    setCancelling(true)
    setCancelError(null)

    try {
      const updated = await cancelTask(id)  // DELETE /api/tasks/:id
      // Update the task state with the returned updated task.
      // setTask(updated) triggers a re-render — the UI shows CANCELLED immediately.
      setTask(updated)
    } catch (err) {
      const data = err.response?.data
      setCancelError(data?.message || 'Failed to cancel task.')
    } finally {
      setCancelling(false)
    }
  }

  // ─── Helper: format datetime ──────────────────────────────────────────────
  const formatDate = (iso) => {
    if (!iso) return '—'
    // new Date(iso) parses "2026-06-22T09:15:00" to a JS Date object.
    // .toLocaleString() formats it with date AND time in the user's locale.
    return new Date(iso).toLocaleString()
  }

  if (loading) return <div className="loading">Loading task details...</div>
  if (error)   return (
    <div>
      <div className="error-box">{error}</div>
      <Link to="/tasks" className="btn btn-secondary">← Back to Tasks</Link>
    </div>
  )

  // At this point, task is guaranteed to be non-null (or we'd have returned above)
  const isCancelled = task.status === 'CANCELLED'

  return (
    <div>
      {/* ── Page Header ────────────────────────────────────────────────── */}
      <div className="page-header">
        <div>
          <Link to="/tasks" style={{ color: 'var(--gray-400)', fontSize: '0.85rem', textDecoration: 'none' }}>
            ← All Tasks
          </Link>
          <h1 className="page-title" style={{ marginTop: '0.25rem' }}>
            {task.taskName}
          </h1>
        </div>
        {/* Only show cancel button if the task is not already cancelled */}
        {!isCancelled && (
          <button
            className="btn btn-danger"
            onClick={handleCancel}
            disabled={cancelling}
          >
            {cancelling ? 'Cancelling...' : 'Cancel Task'}
          </button>
        )}
      </div>

      {/* Success banner — shown only right after task creation */}
      {justCreated && (
        <div className="success-box">
          Task created successfully!
        </div>
      )}

      {/* Cancel error banner */}
      {cancelError && (
        <div className="error-box">{cancelError}</div>
      )}

      {/* ── Task Details Card ───────────────────────────────────────────── */}
      <div className="card">
        <div className="detail-grid">

          {/* Status — full width so the badge stands out */}
          <div className="detail-field" style={{ gridColumn: '1 / -1' }}>
            <span className="detail-label">Status</span>
            <div style={{ marginTop: '0.25rem' }}>
              <StatusBadge status={task.status} />
            </div>
          </div>

          <div className="detail-field">
            <span className="detail-label">Task ID</span>
            <span className="detail-value mono">{task.id}</span>
          </div>

          <div className="detail-field">
            <span className="detail-label">Task Type</span>
            <span className="detail-value">{task.taskType}</span>
          </div>

          <div className="detail-field">
            <span className="detail-label">Retry Count</span>
            <span className="detail-value">{task.retryCount} of {task.maxRetries}</span>
          </div>

          <div className="detail-field">
            <span className="detail-label">Scheduled Time</span>
            <span className="detail-value">{formatDate(task.scheduledTime)}</span>
          </div>

          <div className="detail-field">
            <span className="detail-label">Created At</span>
            <span className="detail-value">{formatDate(task.createdAt)}</span>
          </div>

          <div className="detail-field">
            <span className="detail-label">Updated At</span>
            <span className="detail-value">{formatDate(task.updatedAt)}</span>
          </div>

          {/* Payload — spans both columns, shown as a code block */}
          {task.payload && (
            <div className="detail-field" style={{ gridColumn: '1 / -1' }}>
              <span className="detail-label">Payload</span>
              <pre className="payload-block">
                {/*
                  Try to pretty-print the JSON (2-space indent).
                  If it's not valid JSON (raw string), just show it as-is.
                */}
                {(() => {
                  try { return JSON.stringify(JSON.parse(task.payload), null, 2) }
                  catch { return task.payload }
                })()}
              </pre>
            </div>
          )}
        </div>
      </div>

      {/* ── Footer Actions ──────────────────────────────────────────────── */}
      <div className="flex gap-2 mt-2">
        <Link to="/tasks" className="btn btn-secondary">← Back to Tasks</Link>
        <Link to="/create" className="btn btn-primary">+ New Task</Link>
      </div>
    </div>
  )
}

export default TaskDetails
