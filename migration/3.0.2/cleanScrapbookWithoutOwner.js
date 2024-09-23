db.scrapbook.deleteMany({
    'shared.fr-wseduc-scrapbook-controllers-ScrapbookController|deleteScrapbook': { $ne: true },
    'owner.deleted': true
});