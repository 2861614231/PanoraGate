export const ALL_HOSTS = 'all'
export const UNGROUPED = 'ungrouped'

export function buildGroupTree(groups) {
  const nodes = new Map(groups.map(group => [group.id, { ...group, children: [] }]))
  const roots = []
  for (const node of nodes.values()) {
    const parent = nodes.get(node.parentId)
    if (parent) parent.children.push(node)
    else roots.push(node)
  }
  return roots
}

export function descendants(groups, id) {
  const selected = new Set([id])
  const childrenByParent = new Map()
  for (const group of groups) {
    if (!childrenByParent.has(group.parentId)) childrenByParent.set(group.parentId, [])
    childrenByParent.get(group.parentId).push(group)
  }
  for (const parent of selected) {
    for (const child of childrenByParent.get(parent) || []) selected.add(child.id)
  }
  return selected
}

export function groupPaths(groups) {
  const paths = new Map()
  function visit(nodes, parent = '') {
    for (const node of nodes) {
      const path = parent ? `${parent} / ${node.groupName}` : node.groupName
      paths.set(node.id, path)
      visit(node.children, path)
    }
  }
  visit(buildGroupTree(groups))
  return paths
}
