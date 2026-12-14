import { useState } from 'react'
import { login, register } from './api'

export default function AuthPage({ onLoggedIn }) {
  const [mode, setMode] = useState('login') // 'login' | 'register'
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState('')
  const [fields, setFields] = useState({})
  const [busy, setBusy] = useState(false)

  async function submit(e) {
    e.preventDefault()
    setError('')
    setFields({})
    setBusy(true)
    try {
      if (mode === 'register') {
        await register(email, password)
      }
      // After registering we log in right away so the user lands inside the app.
      onLoggedIn(await login(email, password))
    } catch (err) {
      setError(err.message)
      setFields(err.fields || {})
    } finally {
      setBusy(false)
    }
  }

  return (
    <form className="auth-card" onSubmit={submit}>
      <h1>{mode === 'login' ? 'Log in' : 'Create account'}</h1>

      <label>
        Email
        <input
          type="email"
          value={email}
          onChange={(e) => setEmail(e.target.value)}
          required
          autoComplete="email"
        />
        {fields.email && <small className="field-error">{fields.email}</small>}
      </label>

      <label>
        Password
        <input
          type="password"
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          required
          autoComplete={mode === 'login' ? 'current-password' : 'new-password'}
        />
        {mode === 'register' && !fields.password && (
          <small>8-64 characters, with a letter and a digit</small>
        )}
        {fields.password && <small className="field-error">{fields.password}</small>}
      </label>

      {error && <p className="form-error">{error}</p>}

      <button type="submit" disabled={busy}>
        {busy ? 'Please wait...' : mode === 'login' ? 'Log in' : 'Sign up'}
      </button>

      <p className="switch">
        {mode === 'login' ? 'No account? ' : 'Already registered? '}
        <button
          type="button"
          className="link"
          onClick={() => {
            setMode(mode === 'login' ? 'register' : 'login')
            setError('')
            setFields({})
          }}
        >
          {mode === 'login' ? 'Sign up' : 'Log in'}
        </button>
      </p>
    </form>
  )
}
