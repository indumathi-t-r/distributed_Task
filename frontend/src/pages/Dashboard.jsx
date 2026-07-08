// ─── React Hooks ─────────────────────────────────────────────────────────────
//
// Hooks are special functions that let function components use React features.
// They always start with "use". Two most important ones:
//
//   useState  — gives a component its own private data (state) that persists
//               between renders and triggers a re-render when changed.
//
//   useEffect — runs a side effect (API call, timer, subscription) AFTER the
//               component renders. You can't call async functions directly in
//               the component body — useEffect is the safe place for it.
import { useState, useEffect } from 'react'

// Link is used to render a clickable link that navigates to another page.
import { Link } from 'react-router-dom'

// Our centralized API function — makes the HTTP call to Spring Boot.
import { getAllTasks } from '../api/taskApi'

// Our reusable component — renders the colored status pill.
import StatusBadge from '../components/StatusBadge'

function Dashboard() {
  // ─── useState ──────────────────────────────────────────────────────────────
  //
  // useState(initialValue) returns an array of exactly two things:
  //   [currentValue, setterFunction]
  //
  // Array destructuring gives them names:
  //   const [tasks, setTasks] = useState([])
  //   tasks    → the current value (starts as empty array [])
  //   setTasks → a function you call to UPDATE the value
  //
  // RULE: You must NEVER mutate state directly:
  //   tasks.push(x)     ← WRONG — React won't know something changed
  //   setTasks([...])   ← CORRECT — triggers a re-render with new value
  //
  // Every time setTasks is called, React re-renders this component with the
  // new tasks value. The UI stays in sync with the data automatically.
  const [tasks, setTasks]     = useState([])    // all tasks from the API
  const [loading, setLoading] = useState(true)  // shows "Loading..." while fetching
  const [error, setError]     = useState(null)  // holds error message if fetch fails

  // ─── useEffect ─────────────────────────────────────────────────────────────
  //
  // useEffect(callback, dependencyArray)
  //
  // The dependency array [] (empty) means:
  //   "run this effect ONCE — right after the component first appears on screen"
  //
  // If you put [tasks] in the array:
  //   "run this effect whenever 'tasks' changes"
  //
  // With [] it's equivalent to componentDidMount() in class components.
  // This is where you put code that fetches initial data.
  //
  // Why not just call getAllTasks() at the top level of the function?
  //   React calls the component function on every render (potentially many times).
  //   Calling an API directly there would fire a new request on every re-render.
  //   useEffect with [] fires only once, no matter how many re-renders happen.
  useEffect(() => {
    // We define an async function INSIDE useEffect because useEffect's callback
    // itself cannot be async directly (React doesn't await it).
    const fetchTasks = async () => {
      try {
        const data = await getAllTasks()  // calls GET /api/tasks
        setTasks(data)                    // triggers re-render with task data
      } catch (err) {
        // err.response?.message is the error body from Spring Boot.
        // ?.  is optional chaining — safe if err.response is undefined.
        setError('Failed to load tasks. Is Spring Boot running?')
      } finally {
        // finally block always runs — whether fetch succeeded or failed.
        // Always set loading to false so the spinner goes away.
        setLoading(false)
      }
    }

    fetchTasks()
  }, []) // [] — run once on mount

  // ─── Derived Data ─────────────────────────────────────────────────────────
  //
  // These variables are computed from 'tasks' on every render.
  // No need for useState here — they're not independently stored, just
  // calculated values derived from the main data.
  //
  // Array.filter() returns a new array with only elements that pass the test.
  const total     = tasks.length
  const pending   = tasks.filter(t => t.status === 'PENDING').length
  const queued    = tasks.filter(t => t.status === 'QUEUED').length
  const running   = tasks.filter(t => t.status === 'RUNNING').length
  const success   = tasks.filter(t => t.status === 'SUCCESS').length
  const retry     = tasks.filter(t => t.status === 'RETRY').length
  const dead      = tasks.filter(t => t.status === 'DEAD').length
  const cancelled = tasks.filter(t => t.status === 'CANCELLED').length

  // The 5 most recently created tasks for the "Recent Tasks" table.
  // .slice(0, 5) takes the first 5 elements (tasks are already sorted
  // newest-first by the backend's findAllByOrderByCreatedAtDesc query).
  const recent = tasks.slice(0, 5)

  // ─── Conditional Rendering ────────────────────────────────────────────────
  //
  // JSX is just JavaScript. You can use if/return to render different things
  // depending on state. Here we return early for loading and error states.
  if (loading) return <div className="loading">Loading dashboard...</div>
  if (error)   return <div className="error-box">{error}</div>

  // ─── The Main Render ──────────────────────────────────────────────────────
  //
  // React renders everything returned from here into the DOM.
  // The outer <div className="app-layout"> doesn't exist here — it's in App.jsx.
  // This component only returns its own content.
  return (
    <div>
      {/* Page Header */}
      <div className="page-header">
        <h1 className="page-title">Dashboard</h1>
        {/* Link navigates to /create page without a page reload */}
        <Link to="/create" className="btn btn-primary">+ New Task</Link>
      </div>

      {/* ── Stats Row ─────────────────────────────────────────────────── */}
      {/* stats-grid uses CSS Grid — see index.css for the layout */}
      {/*
        stats-grid uses auto-fit so cards wrap automatically.
        On ~1100px screens these 8 cards form two rows of 4.
        Each inline color is non-zero only — zero counts stay neutral gray.
      */}
      <div className="stats-grid">
        <div className="stat-card">
          <div className="stat-label">Total Tasks</div>
          <div className="stat-value">{total}</div>
        </div>

        <div className="stat-card">
          <div className="stat-label">Pending</div>
          <div className="stat-value" style={{ color: pending > 0 ? '#6b7280' : undefined }}>
            {pending}
          </div>
        </div>

        <div className="stat-card">
          <div className="stat-label">Queued</div>
          <div className="stat-value" style={{ color: queued > 0 ? '#1e40af' : undefined }}>
            {queued}
          </div>
        </div>

        <div className="stat-card">
          <div className="stat-label">Running</div>
          <div className="stat-value" style={{ color: running > 0 ? '#5b21b6' : undefined }}>
            {running}
          </div>
        </div>

        <div className="stat-card">
          <div className="stat-label">Success</div>
          <div className="stat-value" style={{ color: success > 0 ? '#166534' : undefined }}>
            {success}
          </div>
        </div>

        {/* Retrying — amber to signal these will re-run */}
        <div className="stat-card">
          <div className="stat-label">Retrying</div>
          <div className="stat-value" style={{ color: retry > 0 ? '#92400e' : undefined }}>
            {retry}
          </div>
        </div>

        {/* Dead — dark red with a link to the DLQ page when non-zero */}
        <div className="stat-card">
          <div className="stat-label">Dead (DLQ)</div>
          <div className="stat-value" style={{ color: dead > 0 ? '#991b1b' : undefined }}>
            {dead}
          </div>
          {dead > 0 && (
            <Link
              to="/failed"
              style={{ fontSize: '0.75rem', color: '#991b1b', marginTop: '0.4rem', display: 'block' }}
            >
              View →
            </Link>
          )}
        </div>

        <div className="stat-card">
          <div className="stat-label">Cancelled</div>
          <div className="stat-value" style={{ color: cancelled > 0 ? '#ef4444' : undefined }}>
            {cancelled}
          </div>
        </div>
      </div>

      {/* ── Recent Tasks Table ─────────────────────────────────────────── */}
      <div className="card">
        <div className="page-header" style={{ marginBottom: '1rem' }}>
          <span className="section-title">Recent Tasks</span>
          <Link to="/tasks" className="btn btn-secondary">View All</Link>
        </div>

        {recent.length === 0 ? (
          // Conditional rendering with ternary: condition ? <ifTrue> : <ifFalse>
          // This is the JSX equivalent of an if/else inline in the template.
          <div className="empty-state">
            <p>No tasks yet.</p>
            <Link to="/create" className="btn btn-primary">Create your first task</Link>
          </div>
        ) : (
          <table className="task-table">
            <thead>
              <tr>
                <th>Task Name</th>
                <th>Type</th>
                <th>Status</th>
                <th>Scheduled</th>
              </tr>
            </thead>
            <tbody>
              {/*
                .map() is how React renders lists.
                For each task in 'recent', it returns a <tr> element.
                The key prop is required — React uses it to efficiently
                update only the changed rows when data changes.
                Always use a unique ID as the key, never the array index.
              */}
              {recent.map(task => (
                <tr key={task.id}>
                  <td>
                    {/* Link to the detail page — embeds the task ID in the URL */}
                    <Link to={`/tasks/${task.id}`} className="task-name-link">
                      {task.taskName}
                    </Link>
                  </td>
                  <td>{task.taskType}</td>
                  <td>
                    {/* Reusable component — just pass the status prop */}
                    <StatusBadge status={task.status} />
                  </td>
                  <td>
                    {/*
                      task.scheduledTime can be null (run immediately).
                      Optional chaining ?.  means: if scheduledTime is null,
                      don't call .replace() — just return null (renders nothing).
                      .replace('T', ' ') converts "2026-06-25T10:00:00" → "2026-06-25 10:00:00"
                    */}
                    {task.scheduledTime?.replace('T', ' ') ?? '—'}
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

export default Dashboard
