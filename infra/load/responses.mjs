// The decisions the workload takes on the responses it reads, kept apart from the k6 calls so that
// plain tests can see them.
const MILLISECONDS_PER_SECOND = 1000;
const ACCEPTED_STATUS = 202;
const UNAUTHORIZED_STATUS = 401;

export const mapTokenResponseToToken = (body, nowMs) => ({
  accessToken: body.access_token,
  refreshToken: body.refresh_token,
  expiresAtMs: nowMs + body.expires_in * MILLISECONDS_PER_SECOND,
});

export const getTransferOutcome = ({ status, duplicateOf }) => ({
  isAccepted: status === ACCEPTED_STATUS,
  isUnauthorized: status === UNAUTHORIZED_STATUS,
  isDuplicate: duplicateOf !== null,
});
