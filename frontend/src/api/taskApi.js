// ─── How the frontend talks to the backend ───────────────────────────────────
//
// Axios is an HTTP client library — it makes it easy to send GET, POST, DELETE
// requests and handle responses/errors without writing raw fetch() boilerplate.
//
// WHY A SEPARATE API FILE?
//   If you put fetch calls directly inside components, changing the base URL
//   or adding an auth header means editing 10+ components. Centralizing here
//   means one change updates everything.
//
// WHY /api instead of http://localhost:8080/api?
//   Vite's dev proxy (vite.config.js) intercepts any request starting with /api
//   and forwards it to localhost:8080. The browser only ever sees localhost:5173
//   (same origin = no CORS error). In production, an nginx reverse proxy does
//   the same job.
import axios from 'axios'

// axios.create() creates a pre-configured instance.
// Every function below uses this instance — so they all share:
//   - baseURL:       automatically prepended to every URL
//   - Content-Type:  Spring Boot expects JSON; this sets the header automatically
//
// Without this, you'd write the full URL and headers in every single call.
const api = axios.create({
  baseURL: '/api',
  headers: {
    'Content-Type': 'application/json',
  },
})

// ─── API Functions ────────────────────────────────────────────────────────────
//
// Each function is async — it returns a Promise.
// A Promise represents a value that isn't available yet (the HTTP response).
//
// async/await syntax makes Promises read like synchronous code:
//   const response = await api.get('/tasks')
//   ← waits here until the HTTP response arrives, then continues
//
// Without async/await you'd write:
//   api.get('/tasks').then(response => { ... }).catch(error => { ... })
//
// response.data is where Axios puts the parsed JSON body.
// Axios automatically throws an error for HTTP 4xx/5xx responses,
// so the calling component can catch them with try/catch.

// GET /api/tasks → returns array of all tasks
export const getAllTasks = async () => {
  const response = await api.get('/tasks')
  return response.data        // Array of TaskResponse objects
}

// GET /api/tasks/:id → returns one task or throws if not found
export const getTaskById = async (id) => {
  const response = await api.get(`/tasks/${id}`)
  return response.data        // Single TaskResponse object
}

// POST /api/tasks → creates a new task, returns the created task
// taskData is a plain JS object: { taskName, taskType, payload, scheduledTime, maxRetries }
// Axios serializes it to JSON automatically (because Content-Type is application/json)
export const createTask = async (taskData) => {
  const response = await api.post('/tasks', taskData)
  return response.data        // The newly created TaskResponse (HTTP 201)
}

// DELETE /api/tasks/:id → soft-cancels the task, returns updated task
export const cancelTask = async (id) => {
  const response = await api.delete(`/tasks/${id}`)
  return response.data        // TaskResponse with status = "CANCELLED"
}

// GET /api/workers → returns array of live worker heartbeat entries
// Only workers whose Redis key hasn't expired (within last 30s) appear here.
// A crashed worker disappears automatically when its TTL expires.
export const getWorkers = async () => {
  const response = await api.get('/workers')
  return response.data        // Array of WorkerStatusResponse objects
}

// GET /api/leader → returns current leader election state
// { leaderId, schedulerId, isLeader, leaderTtlSeconds }
// leaderId null means no leader is elected (TTL expired or Redis down).
export const getLeaderStatus = async () => {
  const response = await api.get('/leader')
  return response.data        // LeaderStatusResponse object
}
