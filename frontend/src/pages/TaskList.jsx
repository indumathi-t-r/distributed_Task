import { useState, useEffect } from 'react'
import { Link } from 'react-router-dom'
import { getAllTasks } from '../api/taskApi'
import StatusBadge from '../components/StatusBadge'

function TaskList() {
  const [tasks, setTasks]     = useState([])
  const [loading, setLoading] = useState(true)
  const [error, setError]     = useState(null)

  // ─── Filter State ─────────────────────────────────────────────────────────
  //
  // 'filter' controls which tasks are shown.
  // '' means "show all". 'PENDING' means show only pending tasks.
  // This is local UI state — it's never sent to the backend.
  // We filter the already-fetched tasks array in JavaScript (client-side filter).
  const [filter, setFilter] = useState('')

  useEffect(() => {
    const fetchTasks = async () => {
      try {
        const data = await getAllTasks()
        setTasks(data)
      } catch {
        setError('Failed to load tasks. Is Spring Boot running on port 8080?')
      } finally {
        setLoading(false)
      }
    }
    fetchTasks()
  }, [])

  // ─── Derived: filtered list ───────────────────────────────────────────────
  //
  // We derive 'displayedTasks' from state on every render.
  // No extra useState needed — it's always computed from 'tasks' and 'filter'.
  //
  // If filter is '' (empty string), .filter() condition is always true → show all.
  // If filter is 'PENDING', only tasks with status === 'PENDING' pass.
  const displayedTasks = filter
    ? tasks.filter(t => t.status === filter)
    : tasks

  if (loading) return <div className="loading">Loading tasks...</div>
  if (error)   return <div className="error-box">{error}</div>

  return (
    <div>
      <div className="page-header">
        <h1 className="page-title">All Tasks ({displayedTasks.length})</h1>
        <Link to="/create" className="btn btn-primary">+ New Task</Link>
      </div>

      {/* ── Filter Bar ──────────────────────────────────────────────────── */}
      <div className="flex gap-2" style={{ marginBottom: '1rem' }}>
        {/*
          Each button sets the 'filter' state. React re-renders and
          'displayedTasks' is recalculated — the table updates instantly.
          No API call needed — we already have all the data.

          Inline style applies conditional styling: if this filter is active,
          give it a different border to show it's selected.
        */}
        {['', 'PENDING', 'CANCELLED'].map(status => (
          <button
            key={status}
            className="btn btn-secondary"
            onClick={() => setFilter(status)}
            style={{
              borderBottom: filter === status
                ? '2px solid var(--primary)'
                : '2px solid transparent',
              borderRadius: '4px 4px 0 0',
            }}
          >
            {status === '' ? 'All' : status}
          </button>
        ))}
      </div>

      {/* ── Tasks Table ─────────────────────────────────────────────────── */}
      <div className="card">
        {displayedTasks.length === 0 ? (
          <div className="empty-state">
            <p>{filter ? `No ${filter} tasks found.` : 'No tasks yet.'}</p>
            {!filter && (
              <Link to="/create" className="btn btn-primary">Create your first task</Link>
            )}
          </div>
        ) : (
          <table className="task-table">
            <thead>
              <tr>
                <th>Task Name</th>
                <th>Type</th>
                <th>Status</th>
                <th>Retries</th>
                <th>Scheduled</th>
                <th>Created</th>
              </tr>
            </thead>
            <tbody>
              {displayedTasks.map(task => (
                <tr key={task.id}>
                  <td>
                    <div>
                      <Link to={`/tasks/${task.id}`} className="task-name-link">
                        {task.taskName}
                      </Link>
                      {/* Truncated UUID below the task name for reference */}
                      <div className="task-id">{task.id.slice(0, 8)}...</div>
                    </div>
                  </td>
                  <td>{task.taskType}</td>
                  <td><StatusBadge status={task.status} /></td>
                  <td>{task.retryCount} / {task.maxRetries}</td>
                  <td>{task.scheduledTime?.replace('T', ' ') ?? '—'}</td>
                  <td>
                    {/*
                      new Date(task.createdAt) parses the ISO string into a JS Date.
                      .toLocaleDateString() formats it to the user's locale:
                        "6/22/2026" in the US, "22/06/2026" in the UK, etc.
                    */}
                    {new Date(task.createdAt).toLocaleDateString()}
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

export default TaskList
