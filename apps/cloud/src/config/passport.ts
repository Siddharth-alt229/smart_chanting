// apps/cloud/src/config/passport.ts
import passport from "passport";
import { Strategy as LocalStrategy } from "passport-local";
import { UserModel, type UserDoc } from "../models/User.ts";
import { verifyPassword } from "../utils/crypto.ts";

export function configurePassport(scryptN: number): passport.PassportStatic {
  passport.use(
    "local",
    new LocalStrategy(
      {
        usernameField: "identifier",
        passwordField: "password",
        session: false,
      },
      async (identifier, password, done) => {
        try {
          const normalized = String(identifier).trim().toLowerCase();
          const user: UserDoc | null = await UserModel.findOne({
            $or: [{ username: normalized }, { email: normalized }],
          }).exec();

          if (!user) {
            return done(null, false);
          }

          // 3.2: Pass `password` verbatim without trimming
          const ok = await verifyPassword(
            password,
            user.password_hash,
            user.password_salt,
            scryptN,
          );
          if (!ok) {
            return done(null, false);
          }
          return done(null, user);
        } catch (err) {
          return done(err);
        }
      },
    ),
  );
  return passport;
}