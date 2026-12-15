// Tiny API client. It owns the access token and attaches it to every request.
//
// The token lives in localStorage so a page reload keeps you logged in (we have no refresh
// token yet). Trade-off: any XSS bug could read it. See docs/auth-learning-guide.md.

const TOKEN_KEY = 'accessToken'

export const getToken = () => {
  try {
    return localStorage.getItem(TOKEN_KEY)
  } catch {
    return null
  }
}

export const setToken = (token) => {
  try {
    localStorage.setItem(TOKEN_KEY, token)
  } catch {
    /* storage unavailable: user will have to log in again after a reload */
  }
}

export const clearToken = () => {
  try {
    localStorage.removeItem(TOKEN_KEY)
  } catch {
    /* ignore */
  }
}

// Error carrying the backend's { status, error, message, fields } shape.
export class ApiError extends Error {
  constructor(status, body) {
    super(body?.message || `Request failed (${status})`)
    this.status = status
    this.code = body?.error
    this.fields = body?.fields || {}
  }
}

export async function api(path, { method = 'GET', body } = {}) {
  const headers = {}
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const token = getToken()
  if (token) headers.Authorization = `Bearer ${token}` // the browser never adds this by itself => no CSRF

  const res = await fetch(`/api${path}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined,
  })

  const data = res.status === 204 ? null : await res.json().catch(() => null)

  if (!res.ok) {
    // 401 on an authenticated call = expired / revoked token => drop it so the UI shows login.
    // (A failed LOGIN also returns 401, but there is no token to clear in that case.)
    if (res.status === 401 && token) {
      clearToken()
      window.dispatchEvent(new Event('auth:logout'))
    }
    throw new ApiError(res.status, data)
  }
  return data
}

export const register = (email, password) =>
  api('/auth/register', { method: 'POST', body: { email, password } })

export async function login(email, password) {
  const data = await api('/auth/login', { method: 'POST', body: { email, password } })
  setToken(data.accessToken)
  return data.user
}

export const fetchMe = () => api('/users/me')

// Logout is client-side only: the server can't revoke a stateless JWT (see the guide).
export const logout = () => clearToken()

// ---------- short links ----------

// expiresAt: ISO string or undefined (never expires)
export const createUrl = (longUrl, expiresAt) =>
  api('/urls', { method: 'POST', body: { longUrl, expiresAt } })

// Keyset pagination: pass the previous page's nextCursor to get the next page.
export const listUrls = (cursor, size = 10) => {
  const params = new URLSearchParams({ size: String(size) })
  if (cursor != null) params.set('cursor', String(cursor))
  return api(`/urls?${params}`)
}

export const deleteUrl = (code) => api(`/urls/${encodeURIComponent(code)}`, { method: 'DELETE' })
