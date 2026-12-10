const families = {
  ssh: 'ssh',
  mysql: 'database',
  postgresql: 'database',
  redis: 'database',
  rdp: 'desktop',
  vnc: 'desktop'
}

// The authorized list is not filtered by this map. It only selects a web client.
export function connectionFamily(protocol) {
  return Object.hasOwn(families, protocol) ? families[protocol] : undefined
}
