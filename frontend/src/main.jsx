// ─── main.jsx: The entry point ───────────────────────────────────────────────
//
// This is the first JavaScript file that runs in the browser.
// Vite (your build tool) is configured to start from index.html, which has:
//   <div id="root"></div>
//   <script type="module" src="/src/main.jsx"></script>
//
// main.jsx's job: mount the React app into that <div id="root">.

// StrictMode wraps your app during DEVELOPMENT ONLY (not in production builds).
// It intentionally runs effects and renders twice to help you catch bugs:
//   - Warns about deprecated API usage
//   - Detects unexpected side effects in render functions
//   - Highlights components that aren't following best practices
// You can remove it, but it's very helpful while learning.
import { StrictMode } from 'react'

// createRoot is the React 18 API for mounting an app.
// React 18 introduced concurrent rendering — the ability to pause/resume
// rendering to keep the UI responsive. createRoot opts you into that.
import { createRoot } from 'react-dom/client'

// Global styles — applied to the entire app.
// This import makes Vite bundle index.css with your JS and inject it into <head>.
import './index.css'

// Your root component — the entire component tree lives inside App.
import App from './App.jsx'

// document.getElementById('root') finds the <div id="root"> in index.html.
// createRoot(element) tells React to manage that DOM node.
// .render(<App />) renders your entire React tree into it.
//
// From this point on, React owns the #root div. It will update the DOM
// efficiently using its virtual DOM diffing algorithm — only changing the
// parts of the real DOM that actually need to change.
createRoot(document.getElementById('root')).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
