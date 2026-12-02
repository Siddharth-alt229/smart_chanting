// packages/contracts/src/roles.ts
export const ROLE_INT = {
  regular: 0,
  admin: 1,
  root_admin: 2,
} as const;

export const INT_TO_ROLE = {
  0: "regular",
  1: "admin",
  2: "root_admin",
} as const;

export type RoleName = keyof typeof ROLE_INT;
export type RoleCode = (typeof ROLE_INT)[RoleName];

export function roleToInt(role: RoleName | RoleCode): RoleCode {
  if (typeof role === "number") {
    if (role === 0 || role === 1 || role === 2) return role;
    throw new Error(`Invalid role code: ${role}`);
  }
  return ROLE_INT[role];
}

export function intToRole(code: number): RoleName {
  if (code === 0 || code === 1 || code === 2) return INT_TO_ROLE[code];
  throw new Error(`Invalid role integer: ${code}`);
}