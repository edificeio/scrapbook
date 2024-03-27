var counter = 0;
db.scrapbookFolder.find({}).forEach(function (doc) {
  if (doc.title && !doc.name) {
    db.scrapbookFolder.updateOne({ _id: doc._id }, { $set: { name: doc.title } });
    counter++;
  }
});
print("Scrapbook folders updated:" + counter);
