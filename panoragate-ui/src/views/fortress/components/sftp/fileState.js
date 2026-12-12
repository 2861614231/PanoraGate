export const join = (base, name) => `${base === '/' ? '' : base}/${name}`
export const parent = path => path.slice(0, path.lastIndexOf('/')) || '/'
export const validName = name => !!name?.trim() && !['.', '..'].includes(name) && !/[\/\\\x00-\x1f\x7f]/.test(name) && !name.startsWith('.panoragate-')
export function formatBytes(n) {
  const units = ['B', 'KiB', 'MiB', 'GiB', 'TiB']
  let index = 0
  while (n >= 1024 && index < units.length - 1) { n /= 1024; index++ }
  return `${n.toFixed(index ? 1 : 0)} ${units[index]}`
}
export function breadcrumbs(path, root) {
  const result = [{ label: root, path: root }]
  for (const name of path.slice(root.length).split('/').filter(Boolean)) result.push({ label: name, path: join(result.at(-1).path, name) })
  return result
}
export function visibleEntries(entries, hidden) {
  return entries.filter(item => hidden || !item.name.startsWith('.')).sort((a, b) =>
    Number(b.type === 'DIRECTORY') - Number(a.type === 'DIRECTORY') || a.name.localeCompare(b.name, 'zh-CN', { numeric: true }))
}
