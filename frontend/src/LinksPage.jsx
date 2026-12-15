import { useCallback, useEffect, useState } from 'react'
import { createUrl, deleteUrl, listUrls } from './api'
import './links.css'

const PAGE_SIZE = 10

const formatDate = (iso) => (iso ? new Date(iso).toLocaleString() : '—')

function CopyButton({ text }) {
  const [copied, setCopied] = useState(false)
  return (
    <button
      type="button"
      className="secondary"
      onClick={async () => {
        try {
          await navigator.clipboard.writeText(text)
          setCopied(true)
          setTimeout(() => setCopied(false), 1500)
        } catch {
          /* clipboard blocked: the link is still visible to copy by hand */
        }
      }}
    >
      {copied ? 'Copied' : 'Copy'}
    </button>
  )
}

function ShortenForm({ onCreated }) {
  const [longUrl, setLongUrl] = useState('')
  const [expiresAt, setExpiresAt] = useState('') // datetime-local value, local time
  const [error, setError] = useState('')
  const [fields, setFields] = useState({})
  const [busy, setBusy] = useState(false)
  const [created, setCreated] = useState(null)

  async function submit(e) {
    e.preventDefault()
    setError('')
    setFields({})
    setBusy(true)
    try {
      // datetime-local has no time zone; new Date() reads it as local time, toISOString() sends UTC.
      const expiry = expiresAt ? new Date(expiresAt).toISOString() : undefined
      const link = await createUrl(longUrl.trim(), expiry)
      setCreated(link)
      setLongUrl('')
      setExpiresAt('')
      onCreated(link)
    } catch (err) {
      setError(err.message)
      setFields(err.fields || {})
    } finally {
      setBusy(false)
    }
  }

  return (
    <form className="panel shorten" onSubmit={submit}>
      <h2>Shorten a link</h2>
      <label>
        Long URL
        <input
          type="text"
          inputMode="url"
          placeholder="https://example.com/a/very/long/path"
          value={longUrl}
          onChange={(e) => setLongUrl(e.target.value)}
          required
        />
        {fields.longUrl && <small className="field-error">{fields.longUrl}</small>}
      </label>
      <label>
        Expires (optional)
        <input type="datetime-local" value={expiresAt} onChange={(e) => setExpiresAt(e.target.value)} />
        {fields.expiresAt && <small className="field-error">{fields.expiresAt}</small>}
      </label>

      {error && !Object.keys(fields).length && <p className="form-error">{error}</p>}

      <button type="submit" className="primary" disabled={busy}>
        {busy ? 'Shortening...' : 'Shorten'}
      </button>

      {created && (
        <div className="created">
          <a href={created.shortUrl} target="_blank" rel="noreferrer">
            {created.shortUrl}
          </a>
          <CopyButton text={created.shortUrl} />
        </div>
      )}
    </form>
  )
}

// `now` comes from the parent (set when the list was loaded) so rendering stays pure.
function LinksTable({ links, now, onDelete }) {
  if (!links.length) return <p className="empty">No links yet. Shorten one above.</p>
  return (
    <div className="table-wrap">
      <table>
        <thead>
          <tr>
            <th>Short link</th>
            <th>Goes to</th>
            <th className="num">Clicks</th>
            <th>Created</th>
            <th>Expires</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {links.map((l) => {
            const expired = l.expiresAt && new Date(l.expiresAt).getTime() <= now
            return (
              <tr key={l.shortCode} className={expired ? 'expired' : undefined}>
                <td>
                  <a href={l.shortUrl} target="_blank" rel="noreferrer" className="code">
                    /{l.shortCode}
                  </a>
                </td>
                <td className="long" title={l.longUrl}>
                  {l.longUrl}
                </td>
                <td className="num">{l.clickCount}</td>
                <td>{formatDate(l.createdAt)}</td>
                <td>{expired ? 'Expired' : formatDate(l.expiresAt)}</td>
                <td className="actions">
                  <CopyButton text={l.shortUrl} />
                  <button type="button" className="danger" onClick={() => onDelete(l)}>
                    Delete
                  </button>
                </td>
              </tr>
            )
          })}
        </tbody>
      </table>
    </div>
  )
}

export default function LinksPage({ user, onLogout }) {
  const [links, setLinks] = useState([])
  const [nextCursor, setNextCursor] = useState(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [now, setNow] = useState(() => Date.now()) // used to mark expired rows

  // First page, newest first. State is only set in the promise callbacks, i.e. after the
  // request returns, so calling this from the effect below causes no extra render up front.
  const fetchFirstPage = useCallback(
    () =>
      listUrls(null, PAGE_SIZE)
        .then((page) => {
          setLinks(page.items)
          setNextCursor(page.nextCursor)
          setError('')
        })
        .catch((err) => setError(err.message))
        .finally(() => {
          setLoading(false)
          setNow(Date.now())
        }),
    [],
  )

  useEffect(() => {
    fetchFirstPage()
  }, [fetchFirstPage])

  // "Refresh" button: picks up new click counts.
  function refresh() {
    setLoading(true)
    fetchFirstPage()
  }

  async function loadMore() {
    setLoading(true)
    try {
      const page = await listUrls(nextCursor, PAGE_SIZE)
      setLinks((prev) => [...prev, ...page.items])
      setNextCursor(page.nextCursor)
    } catch (err) {
      setError(err.message)
    } finally {
      setLoading(false)
    }
  }

  async function remove(link) {
    if (!window.confirm(`Delete /${link.shortCode}? The short link will stop working.`)) return
    try {
      await deleteUrl(link.shortCode)
      setLinks((prev) => prev.filter((l) => l.shortCode !== link.shortCode))
    } catch (err) {
      setError(err.message)
    }
  }

  return (
    <div className="links-page">
      <header className="topbar">
        <strong>URL Shortener</strong>
        <span>
          {user.email} ({user.role})
          <button type="button" className="secondary" onClick={onLogout}>
            Log out
          </button>
        </span>
      </header>

      <ShortenForm onCreated={(link) => setLinks((prev) => [link, ...prev])} />

      <section className="panel">
        <div className="panel-head">
          <h2>My links</h2>
          <button type="button" className="secondary" onClick={refresh} disabled={loading}>
            Refresh
          </button>
        </div>
        {error && <p className="form-error">{error}</p>}
        {loading && !links.length ? <p className="empty">Loading...</p> : <LinksTable links={links} now={now} onDelete={remove} />}
        {nextCursor != null && (
          <button type="button" className="secondary more" onClick={loadMore} disabled={loading}>
            {loading ? 'Loading...' : 'Load more'}
          </button>
        )}
      </section>
    </div>
  )
}
