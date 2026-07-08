// ─── What is a Component? ────────────────────────────────────────────────────
//
// A React component is a function that:
//   1. Accepts inputs called "props" (properties) — like function parameters
//   2. Returns JSX — a special syntax that looks like HTML but is actually JS
//
// React calls this function every time it needs to render (display) this piece
// of UI. The returned JSX becomes real DOM elements in the browser.
//
// StatusBadge is a "presentational" (or "dumb") component — it has no state,
// no logic, no API calls. It just takes data in (status) and renders HTML out.
// These are the simplest kind of component.

// ─── What is JSX? ────────────────────────────────────────────────────────────
//
// JSX lets you write HTML-like syntax inside JavaScript:
//   return <span className="badge">PENDING</span>
//
// Vite compiles this to:
//   return React.createElement('span', { className: 'badge' }, 'PENDING')
//
// Rules:
//   - Use className instead of class (class is a reserved JS keyword)
//   - Curly braces { } let you embed any JavaScript expression inside JSX
//   - Every component must return a single root element (or a Fragment <>...</>)

// The STATUS_MAP maps each status string → its CSS class name.
// This keeps all the status-to-style logic in one place.
// If you add a new status (e.g., "RUNNING"), add one line here — no other file changes.
const STATUS_MAP = {
  PENDING:   'badge-pending',
  QUEUED:    'badge-queued',
  CANCELLED: 'badge-cancelled',
  RUNNING:   'badge-running',
  SUCCESS:   'badge-success',
  FAILED:    'badge-failed',
  RETRY:     'badge-retry',   // Phase 5: failed but retries remain — waiting for backoff
  DEAD:      'badge-dead',    // Phase 5: exhausted all retries — pushed to DLQ
}

// ─── Props Destructuring ──────────────────────────────────────────────────────
// ({ status }) is ES6 destructuring — instead of writing:
//   function StatusBadge(props) { const status = props.status; ... }
// We write:
//   function StatusBadge({ status }) { ... }
// Same result, less noise.
function StatusBadge({ status }) {
  // STATUS_MAP[status] looks up the CSS class. If status is unknown, falls back to ''.
  const cssClass = STATUS_MAP[status] || ''

  // Template literal `${...}` builds the final className string:
  //   'badge badge-pending'
  // Two CSS classes applied at once — 'badge' styles the pill shape,
  // 'badge-pending' styles the yellow color.
  return (
    <span className={`badge ${cssClass}`}>
      {status}
    </span>
  )
}

// export default makes this the main export of this file.
// Other files import it as: import StatusBadge from './components/StatusBadge'
export default StatusBadge
