import Cookies from 'js-cookie'

const TokenKey = 'PanoraGate-Token'

export function getToken() {
  return Cookies.get(TokenKey)
}

export function setToken(token) {
  return Cookies.set(TokenKey, token, { sameSite: 'Strict', secure: location.protocol === 'https:' })
}

export function removeToken() {
  return Cookies.remove(TokenKey)
}
