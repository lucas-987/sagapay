import { ManifestError, passwordVariableName } from './manifest.mjs';

const EMAIL_DOMAIN = 'sagapay.local';

const mapIdentityToRealmUser = (identity) => {
  const [firstName, ...otherNames] = identity.displayName.split(' ');
  return {
    id: identity.id,
    username: identity.handle,
    enabled: true,
    emailVerified: true,
    firstName,
    ...(otherNames.length > 0 && { lastName: otherNames.join(' ') }),
    email: `${identity.handle}@${EMAIL_DOMAIN}`,
    credentials: [{ type: 'password', value: `\${${passwordVariableName(identity.handle)}}`, temporary: false }],
  };
};

export const generateRealm = (base, identities) => {
  if (!Array.isArray(base.users) || base.users.length > 0) {
    throw new ManifestError('the base realm must hold an empty "users" list: its users come from the manifest');
  }
  return { ...base, users: identities.filter((identity) => identity.login).map(mapIdentityToRealmUser) };
};

export const renderPasswordEnvironment = (identities, getPassword) =>
  identities
    .filter((identity) => identity.login)
    .map((identity) => `${passwordVariableName(identity.handle)}=${getPassword(identity.handle)}\n`)
    .join('');
