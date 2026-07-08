// ─── React Router: How routing works ─────────────────────────────────────────
//
// Traditional websites: clicking a link → browser requests a new HTML page
// from the server → full page reload, all JS state lost.
//
// React Router (client-side routing):
//   - The browser loads ONE HTML file (index.html) with your bundled React app.
//   - React Router watches the URL and renders different components based on it.
//   - Clicking a Link changes the URL and swaps the component — instant, no reload.
//   - The server never receives page navigation requests — only API calls (/api/*).
//
// BrowserRouter — wraps your entire app and gives all child components
//   access to routing. Uses the browser's History API to manage the URL.
//   Must be the outermost wrapper (usually in main.jsx, but here in App.jsx works too).
//
// Routes — the container for all Route definitions. Only ONE route renders
//   at a time — the one whose path matches the current URL.
//
// Route — maps a URL path to a component:
//   path="/tasks"         → render <TaskList />
//   path="/tasks/:id"     → render <TaskDetails /> (with id as a URL parameter)
//   path="*"              → catch-all, matches anything not matched above (404)
import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom'
import Navbar      from './components/Navbar'
import Dashboard   from './pages/Dashboard'
import TaskList    from './pages/TaskList'
import TaskDetails from './pages/TaskDetails'
import CreateTask  from './pages/CreateTask'
import FailedTasks    from './pages/FailedTasks'
import WorkerMonitor  from './pages/WorkerMonitor'
import SystemMetrics  from './pages/SystemMetrics'

function App() {
  // The component tree explains itself:
  //
  //  BrowserRouter
  //  └── div.app-layout          ← full-height flex column
  //      ├── Navbar              ← always visible at top (position: sticky)
  //      ├── main.main-content   ← scrollable content area
  //      │   └── Routes          ← renders ONE matching route component
  //      │       ├── /           → Dashboard
  //      │       ├── /tasks      → TaskList
  //      │       ├── /tasks/:id  → TaskDetails
  //      │       ├── /create     → CreateTask
  //      │       └── *           → redirect to / (handles bad URLs)
  //      └── (future: Footer)
  return (
    <BrowserRouter>
      <div className="app-layout">
        {/* Navbar is OUTSIDE Routes — it renders on every page */}
        <Navbar />

        <main className="main-content">
          <Routes>
            {/* index route — matches exactly "/" */}
            <Route path="/" element={<Dashboard />} />

            {/* /tasks — full task list */}
            <Route path="/tasks" element={<TaskList />} />

            {/*
              /tasks/:id — task detail page.
              :id is a URL parameter — React Router extracts it from the URL
              and makes it available via useParams() inside TaskDetails.
              e.g. /tasks/550e8400 → useParams() returns { id: '550e8400' }
            */}
            <Route path="/tasks/:id" element={<TaskDetails />} />

            {/* /failed — RETRY / DEAD / FAILED tasks + DLQ view */}
            <Route path="/failed" element={<FailedTasks />} />

            {/* /workers — live worker heartbeat monitor */}
            <Route path="/workers" element={<WorkerMonitor />} />

            {/* /metrics — system-wide health snapshot */}
            <Route path="/metrics" element={<SystemMetrics />} />

            {/* /create — new task form */}
            <Route path="/create" element={<CreateTask />} />

            {/*
              Catch-all route — if no other path matches, redirect to home.
              Navigate is like a redirect component — it immediately changes the URL.
            */}
            <Route path="*" element={<Navigate to="/" replace />} />
          </Routes>
        </main>
      </div>
    </BrowserRouter>
  )
}

export default App
