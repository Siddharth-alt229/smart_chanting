// apps/cloud/src/utils/ids.ts
import { Types } from "mongoose";

export function isValidObjectId(id: string): boolean {
  return Types.ObjectId.isValid(id) && new Types.ObjectId(id).toHexString() === id;
}

export function newObjectId(): Types.ObjectId {
  return new Types.ObjectId();
}