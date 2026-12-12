import { getToken } from '@/utils/auth'
import axios from 'axios'
import { receiveDownload } from './receiveDownload'
import request from '@/utils/request'
const root = '/fortress/desktop'
export const desktopTicket = data => request({ url: `${root}/tickets`, method: 'post', data, headers: { repeatSubmit: false } })
export const desktopCapabilities = () => request({ url: `${root}/capabilities` })
export const desktopPolicy = id => request({ url: `${root}/endpoints/${id}/policy` })
export const saveDesktopPolicy = (id, data) => request({ url: `${root}/endpoints/${id}/policy`, method: 'put', data })
export const requestApproval = data => request({ url: `${root}/my/approvals`, method: 'post', data })
export const myApprovals = () => request({ url: `${root}/my/approvals` })
export const desktopApprovals = () => request({ url: `${root}/approvals` })
export const decideApproval = (id, approved, reason) => request({ url: `${root}/approvals/${id}/decision`, method: 'post', data: { approved, reason } })
export const cancelApproval = id => request({ url: `${root}/my/approvals/${id}`, method: 'delete' })
export const desktopSessions = () => request({ url: `${root}/sessions` })
export const desktopEvents = (id, afterId = 0) => request({ url: `${root}/sessions/${id}/events`, params: { afterId } })
export const closeDesktop = id => request({ url: `${root}/sessions/${id}/close`, method: 'post' })
export const desktopRecording = id => request({ url: `${root}/sessions/${id}/recording`, responseType: 'blob', timeout: 120000 })

export const saveDesktopExchange = (grant, data) => request({ url: `${root}/roles/${grant.roleId}/grants/${grant.id}/exchange`, method: 'put', data })
const files = id => `${root}/sessions/${id}/files`
const driveUrl = id => `${import.meta.env.VITE_APP_BASE_API.replace(/\/$/, '')}${files(id)}`
export const driveList = id => request({ url: files(id), silentError: true })
export async function driveUpload(id, file, signal, progress) {
  const { data } = await axios.put(`${driveUrl(id)}/upload`, file, {
    headers: { Authorization: `Bearer ${getToken()}`, 'Content-Type': 'application/octet-stream',
      'X-File-Name': encodeURIComponent(file.name), 'X-File-Size': String(file.size) },
    signal, timeout: 0, onUploadProgress: e => progress(e.loaded)
  })
  if (data.code !== 200) throw new Error(data.msg || '上传失败')
}
export async function driveDownload(id, item, handle, signal, progress) {
  const res = await fetch(`${driveUrl(id)}/download`, { method: 'POST', signal, cache: 'no-store',
    headers: { Authorization: `Bearer ${getToken()}`, 'Content-Type': 'application/json' }, body: JSON.stringify({ name: item.name }) })
  return receiveDownload(res, item.name, item.size, handle, progress)
}
