import type { AppConfig } from "./config/env.ts";
import { DeviceModel } from "./models/Device.ts";
import { TrackModel } from "./models/Track.ts";
import { TransferModel } from "./models/Transfer.ts";
import { deleteRawAssets } from "./services/cloudinary.ts";

export async function cleanupExpiredMediaTransfers(
  config: AppConfig,
): Promise<{ expired: number; assets_deleted: number }> {
  const now = new Date();

  const transfers = await TransferModel.find({
    status: { $in: ["uploading", "ready"] },
    $or: [
      { expires_at: { $lte: now } },
      {
        device_id: {
          $in: await DeviceModel.find({ deleted_at: { $ne: null } })
            .distinct("_id")
            .exec(),
        },
      },
    ],
  }).exec();

  let expired = 0;
  let assetsDeleted = 0;

  for (const transfer of transfers) {
      const publicIds = transfer.files.flatMap((file) =>
        file.parts.map((part) => part.public_id),
      );

      const lyricsAlreadyApplied =
        transfer.purpose === "lyrics_update" &&
        transfer.lyrics_applied_at !== null;

      // Applied lyrics are now owned by the track.
      // Expire the transfer record, but preserve its Cloudinary assets.
      if (!lyricsAlreadyApplied) {
        await deleteRawAssets(config, publicIds);
        assetsDeleted += publicIds.length;
      }

    transfer.status = "expired";
    await transfer.save();

    await TrackModel.updateOne(
      {
        _id: transfer.track_id,
        state: "pending_transfer",
        deleted_at: null,
      },
      { $set: { state: "failed" }, $inc: { revision: 1 } },
    ).exec();

    expired += 1;
  }

  return { expired, assets_deleted: assetsDeleted };
}