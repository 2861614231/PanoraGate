import request from '@/utils/request'

const root = '/fortress/ssh/workspace'
const read = path => request({ url: root + path })
const write = (method, path, data) => request({ method, url: root + path, data, headers: { repeatSubmit: false } })
const segment = value => encodeURIComponent(value)

export const loadPreferences = () => read('/preferences')
export const savePreference = (item, data) => write('put', `/preferences/${segment(item)}`, data)
export const loadFavorites = () => read('/favorites')
export const loadRecent = () => read('/recent')
export const setFavorite = (endpointId, ipId, selected) => write(selected ? 'put' : 'delete', `/favorites/${segment(endpointId)}/${segment(ipId)}`)
export const loadSnippets = () => read('/snippets')
export const saveSnippet = (id, data) => id ? write('put', `/snippets/${segment(id)}`, data) : write('post', '/snippets', data)
export const deleteSnippet = id => write('delete', `/snippets/${segment(id)}`)
