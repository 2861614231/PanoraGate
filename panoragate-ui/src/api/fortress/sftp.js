import request from '@/utils/request'
import { getToken } from '@/utils/auth'
import { receiveDownload } from './receiveDownload'
import axios from 'axios'

const root = id => `/fortress/ssh/sessions/${id}/sftp`
const json = (url, data) => request({ url, method: 'post', data, headers: { repeatSubmit: false }, timeout: 30000 })
export const saveFileGrant = (g, data) => request({ url: `/fortress/ssh/roles/${g.roleId}/grants/${g.id}/sftp`, method: 'put', data })
export const fileEvents = (id, before) => request({ url: `${root(id)}/events`, params: before ? { before } : {} })
export const capabilities = id => request({ url: `${root(id)}/capabilities` })
export const action = (id, data) => json(`${root(id)}/actions`, data)
export const prepare = (id, data) => json(`${root(id)}/transfers`, data)
export const cancel = (id, ticket) => request({ url: `${root(id)}/transfers/${ticket}`, method: 'delete' })
const streamUrl = (id, ticket) => `${import.meta.env.VITE_APP_BASE_API.replace(/\/$/, '')}${root(id)}/transfers/${ticket}`
const auth = () => ({ Authorization: `Bearer ${getToken()}` })

export async function upload(id, ticket, file, signal, progress) {
  const { data } = await axios.put(`${streamUrl(id, ticket)}/upload`, file, {
    signal, timeout: 0, headers: { ...auth(), 'Content-Type': 'application/octet-stream' },
    onUploadProgress: event => progress(event.loaded)
  })
  if (data.code !== 200) throw new Error(data.msg || '上传失败')
}

// A file handle must be obtained in the click event, before the first network await.
export async function download(id, ticket, name, size, handle, signal, progress) {
  if (!handle && size > 64 * 1024 * 1024) throw new Error('超过 64 MiB 请使用支持直接保存的 HTTPS 浏览器')
  const res = await fetch(`${streamUrl(id, ticket)}/download`, { headers: auth(), signal, cache: 'no-store' })
  return receiveDownload(res, name, size, handle, progress)
}
