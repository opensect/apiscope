const SECRET_NAME = /password|passwd|token|secret|api[-_]?key|authorization|credential/i

/** True for field/header names that look like secrets. */
export const isSecretName = (name) => SECRET_NAME.test(name ?? '')
