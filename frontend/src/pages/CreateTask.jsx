// useNavigate is a React Router hook — it gives you a function you can call
// to programmatically navigate to another page (like a redirect after form submit).
import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { createTask } from '../api/taskApi'

function CreateTask() {
  // useNavigate returns a function. Calling navigate('/tasks') changes the URL
  // and renders the TaskList page — without a browser reload.
  const navigate = useNavigate()

  // ─── Controlled Form State ────────────────────────────────────────────────
  //
  // In React, form inputs are "controlled" — meaning React state is the
  // single source of truth for their value, not the DOM.
  //
  // Every input has:
  //   value={formData.taskName}            ← React controls what's displayed
  //   onChange={(e) => setFormData(...)}   ← React updates state on every keystroke
  //
  // This is different from plain HTML where the DOM owns the value.
  // With controlled inputs you always know exactly what the user has typed
  // because it's in React state — useful for validation and submission.
  const [formData, setFormData] = useState({
    taskName:      '',
    taskType:      '',
    payload:       '',
    scheduledTime: '',
    maxRetries:    3,
  })

  // Validation errors — one string per field, or null if no error
  const [errors, setErrors]   = useState({})
  const [submitting, setSubmitting] = useState(false) // disables button during API call
  const [apiError, setApiError]     = useState(null)  // server-side error message

  // ─── Generic onChange Handler ─────────────────────────────────────────────
  //
  // Instead of writing a separate handler for each input, one handler covers all.
  //
  // e is the DOM event object. e.target is the input element.
  //   e.target.name  → the name="" attribute on the input
  //   e.target.value → what the user typed
  //   e.target.type  → "text", "number", "datetime-local", etc.
  //
  // Spread syntax { ...formData } copies all existing fields.
  // [name]: value  uses a computed property key — equivalent to:
  //   const obj = {}; obj[name] = value
  // This sets only the changed field, leaving all others unchanged.
  //
  // For number inputs, valueAsNumber gives the numeric value (not a string).
  // e.target.value for <input type="number"> returns a STRING — "3", not 3.
  // The backend expects an integer, so we coerce it with valueAsNumber.
  const handleChange = (e) => {
    const { name, value, type, valueAsNumber } = e.target
    setFormData(prev => ({
      ...prev,
      [name]: type === 'number' ? valueAsNumber : value,
    }))
    // Clear the error for this field as soon as the user starts typing in it
    if (errors[name]) {
      setErrors(prev => ({ ...prev, [name]: null }))
    }
  }

  // ─── Client-side Validation ───────────────────────────────────────────────
  //
  // We validate before sending to the API to give instant feedback.
  // The backend also validates (via @Valid + @NotBlank etc.) so we're
  // never relying solely on frontend validation for data integrity.
  const validate = () => {
    const newErrors = {}
    if (!formData.taskName.trim()) {
      newErrors.taskName = 'Task name is required'
    }
    if (!formData.taskType.trim()) {
      newErrors.taskType = 'Task type is required'
    }
    if (formData.maxRetries < 0 || formData.maxRetries > 10) {
      newErrors.maxRetries = 'Must be between 0 and 10'
    }
    // Try to parse the payload as JSON if it's provided
    if (formData.payload.trim()) {
      try {
        JSON.parse(formData.payload)
      } catch {
        newErrors.payload = 'Payload must be valid JSON (or leave it empty)'
      }
    }
    return newErrors
  }

  // ─── Form Submit Handler ──────────────────────────────────────────────────
  const handleSubmit = async (e) => {
    // e.preventDefault() stops the browser's default form behavior.
    // By default, submitting a form causes a full page reload with the data
    // in the URL. We want React to handle it instead.
    e.preventDefault()

    const validationErrors = validate()
    if (Object.keys(validationErrors).length > 0) {
      setErrors(validationErrors)
      return   // stop here — don't call the API with invalid data
    }

    setSubmitting(true)
    setApiError(null)

    try {
      // Build the request payload to send to Spring Boot.
      // scheduledTime: the HTML datetime-local input gives "2026-06-25T10:00"
      // but Spring Boot expects "2026-06-25T10:00:00" (with seconds).
      // If empty, send null — Spring Boot accepts null for optional fields.
      const payload = {
        taskName:      formData.taskName.trim(),
        taskType:      formData.taskType.trim().toUpperCase(),
        payload:       formData.payload.trim() || null,
        scheduledTime: formData.scheduledTime
                         ? formData.scheduledTime + ':00'   // add seconds
                         : null,
        maxRetries:    formData.maxRetries,
      }

      const created = await createTask(payload)  // POST /api/tasks

      // Navigate to the new task's detail page after successful creation.
      // The second argument { state: { success: true } } passes data to the
      // next page via React Router's location state — used to show a success banner.
      navigate(`/tasks/${created.id}`, { state: { success: true } })
    } catch (err) {
      // Axios puts the HTTP response body at err.response.data
      // Spring Boot's GlobalExceptionHandler returns { error, message, errors }
      const data = err.response?.data
      if (data?.errors) {
        // Validation errors from the backend: { taskName: "Task name is required" }
        setErrors(data.errors)
      } else {
        setApiError(data?.message || 'Something went wrong. Please try again.')
      }
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <div>
      <div className="page-header">
        <h1 className="page-title">Create Task</h1>
      </div>

      <div className="card">
        {/* Show API-level error (not field errors) at the top */}
        {apiError && <div className="error-box">{apiError}</div>}

        {/*
          onSubmit={handleSubmit} — React calls handleSubmit when the form is submitted.
          This is a React synthetic event — cross-browser compatible, unlike raw DOM events.
        */}
        <form onSubmit={handleSubmit} className="form">

          {/* ── Task Name ──────────────────────────────────────────────── */}
          <div className="form-group">
            <label className="form-label" htmlFor="taskName">
              Task Name <span style={{ color: 'var(--danger)' }}>*</span>
            </label>
            {/*
              htmlFor links the label to the input by ID.
              Clicking the label focuses the input (accessibility).
              In HTML it's `for`, but JSX uses htmlFor because `for` is a JS keyword.
            */}
            <input
              id="taskName"
              name="taskName"           // matches the key in formData
              type="text"
              className={`form-input ${errors.taskName ? 'error' : ''}`}
              value={formData.taskName} // controlled: React drives the displayed value
              onChange={handleChange}   // update state on every keystroke
              placeholder="e.g. send-welcome-email"
            />
            {/* Short-circuit rendering: if errors.taskName is truthy, show the error */}
            {errors.taskName && <span className="form-error">{errors.taskName}</span>}
          </div>

          {/* ── Task Type ──────────────────────────────────────────────── */}
          <div className="form-group">
            <label className="form-label" htmlFor="taskType">
              Task Type <span style={{ color: 'var(--danger)' }}>*</span>
            </label>
            <input
              id="taskType"
              name="taskType"
              type="text"
              className={`form-input ${errors.taskType ? 'error' : ''}`}
              value={formData.taskType}
              onChange={handleChange}
              placeholder="e.g. EMAIL, REPORT, MAINTENANCE"
            />
            {errors.taskType && <span className="form-error">{errors.taskType}</span>}
          </div>

          {/* ── Payload ────────────────────────────────────────────────── */}
          <div className="form-group">
            <label className="form-label" htmlFor="payload">
              Payload <span className="form-hint">(optional JSON)</span>
            </label>
            <textarea
              id="payload"
              name="payload"
              className={`form-textarea ${errors.payload ? 'error' : ''}`}
              value={formData.payload}
              onChange={handleChange}
              placeholder={'{\n  "userId": 42,\n  "template": "welcome"\n}'}
              rows={4}
            />
            {errors.payload && <span className="form-error">{errors.payload}</span>}
            <span className="form-hint">
              Optional JSON data for the task executor to consume.
            </span>
          </div>

          {/* ── Scheduled Time ─────────────────────────────────────────── */}
          <div className="form-group">
            <label className="form-label" htmlFor="scheduledTime">
              Scheduled Time <span className="form-hint">(optional — leave blank to run immediately)</span>
            </label>
            {/*
              type="datetime-local" renders a native date+time picker.
              Its value format is "2026-06-25T10:00" (no seconds, no timezone).
              We add ":00" when submitting to make Spring Boot happy.
            */}
            <input
              id="scheduledTime"
              name="scheduledTime"
              type="datetime-local"
              className="form-input"
              value={formData.scheduledTime}
              onChange={handleChange}
            />
          </div>

          {/* ── Max Retries ────────────────────────────────────────────── */}
          <div className="form-group">
            <label className="form-label" htmlFor="maxRetries">
              Max Retries <span className="form-hint">(0–10, default 3)</span>
            </label>
            <input
              id="maxRetries"
              name="maxRetries"
              type="number"
              min="0"
              max="10"
              className={`form-input ${errors.maxRetries ? 'error' : ''}`}
              value={formData.maxRetries}
              onChange={handleChange}
              style={{ maxWidth: '120px' }}
            />
            {errors.maxRetries && <span className="form-error">{errors.maxRetries}</span>}
          </div>

          {/* ── Actions ────────────────────────────────────────────────── */}
          <div className="flex gap-2 mt-1">
            <button
              type="submit"
              className="btn btn-primary"
              disabled={submitting}  // prevents double-submit during API call
            >
              {/* Ternary — show different label while the API call is in progress */}
              {submitting ? 'Creating...' : 'Create Task'}
            </button>
            <button
              type="button"
              className="btn btn-secondary"
              onClick={() => navigate(-1)}  // navigate(-1) = browser back button
              disabled={submitting}
            >
              Cancel
            </button>
          </div>
        </form>
      </div>
    </div>
  )
}

export default CreateTask
