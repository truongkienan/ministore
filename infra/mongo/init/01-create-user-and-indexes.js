// Runs once, on first container start, when the data directory is empty.
// Creates the notification-service database, its user, and the indexes
// specified in docs/database-design.md.

const dbName = process.env.MONGO_APP_DB;
const appUser = process.env.MONGO_APP_USER;
const appPassword = process.env.MONGO_APP_PASSWORD;

const appDb = db.getSiblingDB(dbName);

appDb.createUser({
  user: appUser,
  pwd: appPassword,
  roles: [{ role: "readWrite", db: dbName }]
});

appDb.createCollection("notifications");

appDb.notifications.createIndex({ customerId: 1, createdAt: -1 });
appDb.notifications.createIndex({ status: 1, createdAt: 1 });
// TASK-114 widened this from { sourceEventId: 1 }. One event now produces TWO
// documents - an in-app message and an email - so the single-field index would
// reject the second. Exactly one notification per event PER CHANNEL is the
// property that was actually wanted. MongoIndexConfig drops the old one on
// databases that still have it; this script only ever runs on an empty one.
appDb.notifications.createIndex({ sourceEventId: 1, channel: 1 }, { unique: true });

print("Created " + dbName + " with user " + appUser + " and 3 indexes.");
