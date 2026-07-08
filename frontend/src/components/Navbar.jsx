// NavLink and Link both render an <a> tag, but come from React Router
// (react-router-dom) — they navigate between pages WITHOUT a full browser
// refresh. This is what makes a React app feel fast.
//
// Difference between Link and NavLink:
//   Link       → basic navigation, no automatic styling
//   NavLink    → like Link, but React Router automatically adds the CSS class
//               "active" to the link that matches the current URL
//               Our CSS has:  .navbar-links a.active { color: white; }
//               So the current page link is highlighted automatically.
//
// Without React Router you'd use <a href="..."> which causes a full page
// reload and loses all React state. React Router intercepts the click,
// updates the URL, and swaps the component — instant, no reload.
import { NavLink, Link } from 'react-router-dom'

function Navbar() {
  return (
    <nav className="navbar">
      {/* Brand logo / home link */}
      <Link to="/" className="navbar-brand">
        Task Scheduler
      </Link>

      {/* Navigation links */}
      <div className="navbar-links">
        {/*
          to="/" — navigates to the Dashboard page
          end   — without this prop, NavLink "/" would ALWAYS be "active" because
                  every URL starts with "/". The `end` prop makes it only match
                  the exact path "/", not "/tasks" or "/create".
        */}
        <NavLink to="/" end>Dashboard</NavLink>
        <NavLink to="/tasks">All Tasks</NavLink>
        <NavLink to="/failed">Failed Tasks</NavLink>
        <NavLink to="/workers">Workers</NavLink>
        <NavLink to="/metrics">Metrics</NavLink>
        <NavLink to="/create">Create Task</NavLink>
      </div>
    </nav>
  )
}

export default Navbar
