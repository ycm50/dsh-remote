window.__ModuleLoader__.load({
  id: '@local/dsh-remote',
  factory(require) {
    const React = require('react')
    const h = React.createElement
    const DEFAULT_CONTROL = 'http://127.0.0.1:48766'

    const styles = {
      wrap: { display: 'flex', flexDirection: 'column', gap: '18px', padding: '4px 2px', maxWidth: '640px' },
      lead: { margin: 0, opacity: 0.75, fontSize: '13px', lineHeight: 1.6 },
      card: { border: '1px solid var(--dsw-alias-border, rgba(128,128,128,0.25))', borderRadius: '12px', padding: '16px', display: 'flex', flexDirection: 'column', gap: '14px' },
      row: { display: 'flex', alignItems: 'center', gap: '12px' },
      label: { flex: 1, fontWeight: 500 },
      hint: { fontSize: '12px', opacity: 0.65, lineHeight: 1.5 },
      input: { width: '110px', padding: '7px 10px', borderRadius: '8px', border: '1px solid var(--dsw-alias-border, rgba(128,128,128,0.35))', background: 'var(--dsw-alias-surface-sunken, transparent)', color: 'inherit', font: 'inherit' },
      button: { padding: '7px 14px', borderRadius: '8px', border: '1px solid var(--dsw-alias-border, rgba(128,128,128,0.35))', background: 'var(--dsw-alias-surface, transparent)', color: 'inherit', font: 'inherit', cursor: 'pointer' },
      primary: { background: 'var(--dsw-alias-accent, #2f6fe4)', borderColor: 'transparent', color: '#fff' },
      token: { fontFamily: 'ui-monospace, Menlo, Consolas, monospace', fontSize: '12px', wordBreak: 'break-all', padding: '8px 10px', borderRadius: '8px', background: 'var(--dsw-alias-surface-sunken, rgba(128,128,128,0.12))' },
      error: { color: 'var(--dsw-alias-critical, #d33)', fontSize: '13px' },
      ok: { color: 'var(--dsw-alias-success, #2a2)', fontSize: '13px' },
      dotOn: { display: 'inline-block', width: '8px', height: '8px', borderRadius: '50%', background: '#2ecc71', marginRight: '8px' },
      dotOff: { display: 'inline-block', width: '8px', height: '8px', borderRadius: '50%', background: '#9aa0aa', marginRight: '8px' },
      qrWrap: { display: 'flex', gap: '16px', alignItems: 'center', flexWrap: 'wrap' },
      qrBox: { display: 'inline-block', background: '#ffffff', padding: '8px', borderRadius: '12px', lineHeight: 0, flexShrink: 0 },
      qrInfo: { flex: 1, minWidth: '200px', display: 'flex', flexDirection: 'column', gap: '8px' },
    }

    function controlBase() {
      try {
        const saved = window.localStorage.getItem('dshRemoteControl')
        if (saved) return saved.replace(/\/+$/, '')
      } catch (e) { /* storage unavailable */ }
      return DEFAULT_CONTROL
    }

    function copyText(text) {
      if (navigator.clipboard && navigator.clipboard.writeText) return navigator.clipboard.writeText(text)
      return new Promise((resolve, reject) => {
        try {
          const area = document.createElement('textarea')
          area.value = text
          area.style.position = 'fixed'
          area.style.opacity = '0'
          document.body.appendChild(area)
          area.select()
          document.execCommand('copy')
          document.body.removeChild(area)
          resolve()
        } catch (e) {
          reject(e)
        }
      })
    }

    function request(path, init) {
      return fetch(controlBase() + path, {
        ...init,
        headers: { 'content-type': 'application/json', ...(init && init.headers ? init.headers : {}) },
      }).then(async (response) => {
        const text = await response.text()
        let body = null
        try { body = JSON.parse(text) } catch (e) { body = null }
        if (!response.ok) throw new Error((body && body.error && body.error.message) || ('HTTP ' + response.status))
        return body
      })
    }

    function RemoteSettings() {
      const [state, setState] = React.useState(null)
      const [portText, setPortText] = React.useState('')
      const [error, setError] = React.useState('')
      const [notice, setNotice] = React.useState('')
      const [busy, setBusy] = React.useState(false)
      const [showToken, setShowToken] = React.useState(false)
      const [controlUrl, setControlUrl] = React.useState(controlBase())
      const [connect, setConnect] = React.useState(null)

      const loadConnect = React.useCallback((refresh) => {
        request('/dsh-remote/connect' + (refresh ? '?refresh=1' : ''))
          .then((value) => setConnect(value))
          .catch(() => { /* keep the previous QR */ })
      }, [])

      const load = React.useCallback(() => {
        setError('')
        request('/dsh-remote/state')
          .then((value) => { setState(value); setPortText(String(value.port || value.configuredPort || '')); loadConnect(false) })
          .catch((e) => setError('无法连接本地控制端口：' + e.message + '（确认插件已启用，或在上方填写控制地址）'))
      }, [loadConnect])

      React.useEffect(() => { load() }, [load])

      const mutate = (path, body) => {
        setBusy(true)
        setNotice('')
        request(path, { method: 'POST', body: JSON.stringify(body || {}) })
          .then((value) => { setState(value); setPortText(String(value.port || value.configuredPort || '')); setNotice('已保存'); loadConnect(false) })
          .catch((e) => setError(e.message))
          .finally(() => setBusy(false))
      }

      const running = state && state.running
      const urls = state && state.urls ? state.urls : []

      return h('div', { style: styles.wrap },
        h('p', { style: styles.lead }, '手机与电脑在同一局域网时，用 Android 客户端或手机浏览器查看并控制本机所有 DSH 会话。')
        , error ? h('div', { style: styles.error }, error) : null
        , notice ? h('div', { style: styles.ok }, notice) : null,

        h('div', { style: styles.card },
          h('div', { style: styles.row },
            h('div', { style: styles.label },
              h('span', { style: running ? styles.dotOn : styles.dotOff }),
              running ? '服务运行中' : '服务已停止'
            ),
            h('button', {
              style: { ...styles.button, ...(running ? {} : styles.primary) },
              disabled: busy,
              onClick: () => mutate('/dsh-remote/config', { enabled: !running }),
            }, running ? '停止' : '启动')
          ),
          urls.length > 0 ? h('div', { style: styles.hint }, '手机访问：' + urls.join('　')) : null,
          state && state.clients !== undefined ? h('div', { style: styles.hint }, '当前连接数：' + state.clients) : null
        ),

        h('div', { style: styles.card },
          h('div', { style: styles.row },
            h('div', { style: styles.label }, '扫码连接（自动识别局域网 IP）'),
            h('button', { style: styles.button, disabled: busy, onClick: () => loadConnect(true) }, '刷新 IP')
          ),
          connect
            ? h('div', { style: styles.qrWrap },
                h('div', { style: styles.qrBox, dangerouslySetInnerHTML: { __html: connect.qrSvg || '' } }),
                h('div', { style: styles.qrInfo },
                  h('div', { style: styles.hint }, '手机打开「DSH 遥控」：连接页或设置页 →「扫码」，自动填入地址与 Token。'),
                  h('div', { style: styles.token }, connect.webUrl || ''),
                  h('div', { style: styles.row },
                    h('button', {
                      style: styles.button,
                      onClick: () => {
                        copyText(connect.webUrl || '')
                          .then(() => { setNotice('连接地址已复制'); setError('') })
                          .catch(() => setError('复制失败，请手动选择文本复制'))
                      },
                    }, '复制地址')
                  ),
                  h('div', { style: styles.hint },
                    (connect.lanIp ? '局域网 IP：' + connect.lanIp : '未检测到局域网地址')
                    + (connect.lanIps && connect.lanIps.length > 1 ? '（候选：' + connect.lanIps.join(' / ') + '）' : '')
                  )
                )
              )
            : h('div', { style: styles.hint }, '正在检测局域网地址…')
        ),

        h('div', { style: styles.card },
          h('div', { style: styles.row },
            h('div', { style: styles.label }, '端口'),
            h('input', {
              style: styles.input,
              value: portText,
              inputMode: 'numeric',
              disabled: busy,
              onChange: (e) => setPortText(String(e.target.value).replace(/[^0-9]/g, '').slice(0, 5)),
            }),
            h('button', {
              style: styles.button,
              disabled: busy || !portText,
              onClick: () => mutate('/dsh-remote/config', { port: Number(portText) }),
            }, '应用')
          ),
          h('div', { style: styles.hint }, '修改端口会重启监听；正在连接的手机需要重新填写端口。')
        ),

        h('div', { style: styles.card },
          h('div', { style: styles.row },
            h('div', { style: styles.label }, '访问 Token'),
            h('button', { style: styles.button, onClick: () => setShowToken(!showToken) }, showToken ? '隐藏' : '显示'),
            h('button', {
              style: styles.button,
              onClick: () => {
                const value = state ? state.token : ''
                copyText(value)
                  .then(() => { setNotice('Token 已复制'); setError('') })
                  .catch(() => setError('复制失败，请手动选择文本复制'))
              },
            }, '复制'),
            h('button', {
              style: { ...styles.button, ...styles.primary },
              disabled: busy,
              onClick: () => mutate('/dsh-remote/token'),
            }, '刷新')
          ),
          state ? h('div', { style: styles.token }, showToken ? state.token : '•'.repeat(Math.min(32, String(state.token || '').length))) : null,
          h('div', { style: styles.hint }, '刷新后旧 token 立即失效，手机端需要重新填写。')
        ),

        h('div', { style: styles.card },
          h('div', { style: styles.row }, h('div', { style: styles.label }, '本地控制地址')),
          h('input', {
            style: { ...styles.input, width: '100%' },
            value: controlUrl,
            onChange: (e) => setControlUrl(e.target.value),
            onBlur: () => { try { window.localStorage.setItem('dshRemoteControl', controlUrl) } catch (e) { /* ignore */ } load() },
          }),
          h('div', { style: styles.hint }, '默认 http://127.0.0.1:48766，对应插件配置里的 controlPort。')
        )
      )
    }

    return {
      inject: ['slots'],
      apply(ctx) {
        ctx.slots.inject('settings.section', () => ctx.slots.register({
          name: 'settings.section',
          id: 'dsh-remote',
          order: 45,
          label: () => '手机遥控',
        }, RemoteSettings))
      },
    }
  },
})