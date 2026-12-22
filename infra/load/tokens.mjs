// A token is replaced once `marginMs` or less of its life is left, so that no request carries one
// that expires on the way. A refresh the identity provider refuses falls back to a new login.
export const createTokenCache = ({ login, refresh, now, marginMs, initial }) => {
  const tokens = new Map(Object.entries(initial));

  const getAccessToken = (handle) => {
    let token = tokens.get(handle);
    if (token === undefined) {
      token = login(handle);
    } else if (token.expiresAtMs - now() <= marginMs) {
      token = refresh(token.refreshToken) ?? login(handle);
    }
    tokens.set(handle, token);
    return token.accessToken;
  };

  return { getAccessToken };
};
