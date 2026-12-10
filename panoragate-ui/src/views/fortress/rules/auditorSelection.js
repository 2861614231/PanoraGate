export function auditorLabel(userId, user) {
  return user?.nickName || user?.userName || `用户 #${userId}`
}

export function seedAuditorSelection(ids, known) {
  return new Map(ids.map(id => [id, known.get(id)]))
}

export function changeAuditorSelection(selection, users, selected) {
  const next = new Map(selection)
  for (const user of users) {
    if (selected) next.set(user.userId, user)
    else next.delete(user.userId)
  }
  return next
}
