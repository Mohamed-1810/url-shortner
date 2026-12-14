import { useEffect, useState } from 'react'
import AuthPage from './AuthPage'
import { fetchMe, getToken, logout } from './api'
import './auth.css'

function App() {
  const [user, setUser] = useState(null)
  // If a token exists, we are "checking" until /users/me confirms it is still valid.
  const [checking, setChecking] = useState(() => Boolean(getToken()))

  // On page load: restore the session from the stored token.
  useEffect(() => {
    if (!getToken()) return
    fetchMe()
      .then(setUser)
      .catch(() => {}) // a 401 already cleared the token inside api()
      .finally(() => setChecking(false))
  }, [])

  // api() fires this event when the server rejects our token (expired, banned, ...).
  useEffect(() => {
    const onLogout = () => setUser(null)
    window.addEventListener('auth:logout', onLogout)
    return () => window.removeEventListener('auth:logout', onLogout)
  }, [])

  if (checking) return <main className="center">Loading...</main>

  if (!user) return <main className="center"><AuthPage onLoggedIn={setUser} /></main>

  return (
    <main className="center">
      <div className="auth-card">
        <h1>Welcome</h1>
        <p>
          Logged in as <strong>{user.email}</strong> ({user.role})
        </p>
        <p><small>The URL shortener UI goes here next.</small></p>
        <button
          onClick={() => {
            logout()
            setUser(null)
          }}
        >
          Log out
        </button>
      </div>
    </main>
  )
}

export default App
