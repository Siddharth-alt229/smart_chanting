// apps/cloud/src/routes/devices.ts — invite routes (2.4, 2.5, 2.7)
// Replace POST /:id/invites and DELETE /:id/invites/:inviteId handlers with:
  router.post(
    "/:id/invites",
    requireDeviceRole("admin", "id"),
    asyncHandler(async (req, res) => {
      const identifier = requireNonEmptyString(req.body?.identifier, "identifier", 1, 120);
      const role = req.body?.role;
      if (
        role !== "regular" &&
        role !== "admin" &&
        role !== "root_admin" &&
        role !== 0 &&
        role !== 1 &&
        role !== 2
      ) {
        throw new AppError(400, "VALIDATION_FAILED", "Invalid role");
      }
      const created = await createDeviceInvite({
        deviceId: String(req.params.id),
        actorUserId: String(req.auth!.user._id),
        identifier,
        requestedRole: role,
      });
      res.status(201).json({
        id: String(created._id),
        device_id: String(created.device_id),
        invitee_user_id: String(created.invitee_user_id),
        invited_by: String(created.invited_by),
        role: intToRole(created.role),
        status: created.status,
        expires_at: created.expires_at.toISOString(),
      });
    }),
  );

  router.delete(
    "/:id/invites/:inviteId",
    asyncHandler(async (req, res) => {
      const cancelled = await cancelInvite({
        inviteId: String(req.params.inviteId),
        deviceId: String(req.params.id),
        actorUserId: String(req.auth!.user._id),
      });
      res.json({ id: String(cancelled._id), status: cancelled.status });
    }),
  );