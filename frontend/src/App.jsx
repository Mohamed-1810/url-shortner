import { useEffect, useState } from 'react'
import AuthPage from './AuthPage'
import LinksPage from './LinksPage'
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
    <LinksPage
      user={user}
      onLogout={() => {
        logout()
        setUser(null)
      }}
    />
  )
}

export default App
