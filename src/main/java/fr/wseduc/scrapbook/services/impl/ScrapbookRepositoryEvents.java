package fr.wseduc.scrapbook.services.impl;

import com.mongodb.QueryBuilder;
import fr.wseduc.mongodb.MongoQueryBuilder;
import fr.wseduc.mongodb.MongoUpdateBuilder;
import fr.wseduc.scrapbook.Scrapbook;
import fr.wseduc.scrapbook.services.ExportResult;
import io.vertx.core.*;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.entcore.common.folders.impl.DocumentHelper;
import org.entcore.common.mongodb.MongoDbConf;
import org.entcore.common.service.impl.MongoDbRepositoryEvents;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static fr.wseduc.mongodb.MongoDb.isOk;
import static fr.wseduc.mongodb.MongoDb.toErrorStr;

public class ScrapbookRepositoryEvents extends MongoDbRepositoryEvents {
    static final String MANAGER_RIGHT = "fr-wseduc-scrapbook-controllers-ScrapbookController|deleteScrapbook";
    public ScrapbookRepositoryEvents(Vertx vertx) {
        super(vertx, MANAGER_RIGHT,null,null);
    }

    @Override
    public void exportResources(final JsonArray resourcesIds, boolean exportDocuments, boolean exportSharedResources, String exportId, String userId, JsonArray g, String exportPath, String locale, String host, Handler<Boolean> handler) {
        this.doExportResources(resourcesIds, exportDocuments, exportSharedResources, exportId, userId, g, exportPath, locale, host, e -> handler.handle(e.getStatus()));
    }

    public void exportResourcesAndReturnPath(final JsonArray resourcesIds, boolean exportDocuments, boolean exportSharedResources, String exportId, String userId, JsonArray g, String exportPath, String locale, String host, Handler<ExportResult> handler) {
        this.doExportResources(resourcesIds, exportDocuments, exportSharedResources, exportId, userId, g, exportPath, locale, host, handler);
    }

    private void doExportResources(final JsonArray resourcesIds, boolean exportDocuments, boolean exportSharedResources, String exportId, String userId, JsonArray g, String exportPath, String locale, String host, Handler<ExportResult> handler) {
        final QueryBuilder findByAuthor = QueryBuilder.start("author.userId").is(userId);
        final QueryBuilder findByOwner = QueryBuilder.start("owner.userId").is(userId);
        final QueryBuilder findByAuthorOrOwner = QueryBuilder.start().or(findByAuthor.get(), findByOwner.get());

        final QueryBuilder findByShared = QueryBuilder.start().or(
                QueryBuilder.start("shared.userId").is(userId).get(),
                QueryBuilder.start("shared.groupId").in(g).get()
        );
        final QueryBuilder findByAuthorOrOwnerOrShared = !exportSharedResources ? findByAuthorOrOwner : QueryBuilder.start().or(
                findByAuthorOrOwner.get(),
                findByShared.get()
        );
        final JsonObject query;

        if (resourcesIds == null) {
            query = MongoQueryBuilder.build(findByAuthorOrOwnerOrShared);
        } else {
            final QueryBuilder limitToResources = findByAuthorOrOwnerOrShared.and(
                    QueryBuilder.start("_id").in(resourcesIds).get()
            );
            query = MongoQueryBuilder.build(limitToResources);
        }

        final AtomicBoolean exported = new AtomicBoolean(false);

        mongo.find(Scrapbook.SCRAPBOOK_COLLECTION, query, event -> {
            final JsonArray results = event.body().getJsonArray("results");

            if ("ok".equals(event.body().getString("status")) && results != null) {
                for (int i = results.size(); i-- > 0; ) {
                    final JsonObject scrapbook = results.getJsonObject(i);
                    DocumentHelper.clearComments(scrapbook, true);
                    scrapbook.remove("pages");
                }

                final Map<String, JsonObject> scrapbookById = results.stream()
                        .map(res -> ((JsonObject) res))
                        .collect(Collectors.toMap(e -> e.getString("_id"), e -> e));
                final QueryBuilder findByScrapbookIds = QueryBuilder.start("scrapbook.$id").in(scrapbookById.keySet());
                final JsonObject scrapbookPagesQuery = MongoQueryBuilder.build(findByScrapbookIds);
                mongo.find(Scrapbook.SCRAPBOOK_PAGE_COLLECTION, scrapbookPagesQuery, eventSearchPages -> {
                    if (isOk(eventSearchPages.body())) {
                        final JsonArray pages = eventSearchPages.body().getJsonArray("results");
                        mergePagesInScrapbooks(results, pages);
                        createExportDirectory(exportPath, locale, path -> {
                            if (path != null) {
                                final Handler<Boolean> finish = bool -> {
                                    if (bool) {
                                        exportFiles(results, path, new HashSet<>(), exported, e -> handler.handle(new ExportResult(e, path)));
                                    } else {
                                        // Should never happen, export doesn't fail if docs export fail.
                                        handler.handle(new ExportResult(exported.get(), path));
                                    }
                                };
                                if (exportDocuments) {
                                    exportDocumentsDependancies(results, path, finish);
                                } else {
                                    finish.handle(Boolean.TRUE);
                                }
                            } else {
                                handler.handle(new ExportResult(exported.get(), path));
                            }
                        });
                    } else {
                        log.error(title + " : Could not findscrapbookg pages : " + scrapbookPagesQuery.encode(),
                                eventSearchPages.body().getString("message"));
                        handler.handle(new ExportResult(exported.get(), ""));
                    }
                });
            } else {
                log.error(title + " : Could not proceed query " + query.encode(),
                        event.body().getString("message"));
                handler.handle(new ExportResult(exported.get(), ""));
            }
        });
    }

    /**
     * Recreate the field "pages" of each scrapbook with the list of pages related to the scrapbooks.
     *
     * @param scrapbooks The scrapbooks for which we must populate the field "pages"
     * @param pages      The pages whose scrapbook parent are in {@param scrapbooks}
     */
    private void mergePagesInScrapbooks(JsonArray scrapbooks, JsonArray pages) {
        final Map<String, JsonObject> pagesById = pages == null ?
                Collections.emptyMap() :
                pages.stream().filter(Objects::nonNull).map(p -> (JsonObject) p)
                        .collect(Collectors.toMap(e -> e.getString("_id"), e -> e));
        for (Object element : scrapbooks) {
            final JsonObject scrapbook = (JsonObject) element;
            final String scrapbookId = scrapbook.getString("_id");
            final JsonArray pageOrder = scrapbook.getJsonArray("pageOrder");
            final JsonArray scrapbookPages = new JsonArray();
            if (pageOrder != null) {
                for (Object pageId : pageOrder) {
                    final JsonObject page = pagesById.get(pageId);
                    if (page == null) {
                        log.warn("The scrapbook " + scrapbookId + " referred to the page " + pageId + " that could not be found");
                    } else {
                        page.remove("lock");
                        DocumentHelper.clearComments(page, true);
                        scrapbookPages.add(page);
                    }
                }
            }
            scrapbook.remove("pageOrder");
            scrapbook.put("pages", scrapbookPages);
        }
    }

    @Override
    public void importResources(String importId, String userId, String userLogin, String userName, String importPath, String locale, String host, boolean forceImportAsDuplication, Handler<JsonObject> handler) {
        final JsonObject duplicateSuffixWrapper = new JsonObject();

        final Future<Map<String, JsonObject>> readDirs = this.readAllDocumentsFromDir(importPath, userId, userName);
        final Future<String> dupSuffix = this.getDuplicateSuffix(locale);

        final Promise<Map<String, JsonObject>> promise = Promise.promise();
        CompositeFuture.join(readDirs, dupSuffix).onComplete(ftr -> {
            duplicateSuffixWrapper.put("str", dupSuffix.result());
            if (readDirs.succeeded()) {
                promise.complete(readDirs.result());
            } else {
                // Error in readDirs
                handler.handle(new JsonObject()
                        .put("resourcesNumber", Integer.toString(0))
                        .put("duplicatesNumber", Integer.toString(0))
                        .put("errorsNumber", Integer.toString(1))
                        .put("resourcesIdsMap", new JsonObject())
                        .put("duplicatesNumberMap", new JsonObject())
                        .put("mainResourceName", "")
                );
                promise.fail("readDirs.failed");
            }
        });
        promise.future().onSuccess(docs -> {
            final List<Future> collFutures = new LinkedList<>();
            final List<Future> collFuturesChain = new LinkedList<Future>();

            /**
             Collections depending on others are expected to be bigger than the collections they depend on.
             e.g. Forum posts depend on their thread and there are more forum posts than there are forum threads.

             Thus, it is worth the extra memory avoiding to loop multiple times on the depending collections for id changes.
             */
            Map<String, String> previousIdsMapCombined = new HashMap<>();
            // Should be Map<String, Map<String, String>> but casting to JsonObject fails...
            Map<String, Map<String, Object>> previousIdsMapByCollection = new HashMap<>();

            String mainResourceName = MongoDbConf.getInstance().getCollection();
            final ArrayList<JsonObject> collectionDocs = new ArrayList<>(docs.size());

            // Sort documents depending on their collection
            for (Map.Entry<String, JsonObject> entry : docs.entrySet()) {
                if (entry == null || entry.getKey() == null || entry.getValue() == null) {
                    continue;
                }

                final JsonObject finalDoc = sanitiseDocument(entry.getValue(), mainResourceName, "", importId, userId, userLogin, userName);
                if (finalDoc != null) {
                    collectionDocs.add(finalDoc);
                }
            }

            if (collectionDocs.size() != 0) {
                Future<JsonObject> collDone = Future.future();
                Future<JsonObject> collChain = Future.future();

                // Import collections one by one because we might need to apply id changes
                Handler<AsyncResult<JsonObject>> importNextCollection = previousResult -> {
                    // The heuristic is to rename only the master element and not its dependants, since they should be confined to it
                    boolean hint = true;

                    final Map<String, JsonArray> pagesByScrapbookOldId = extractPagesByScrapbookOldIds(collectionDocs);

                    MongoDbRepositoryEvents.importDocuments(mainResourceName, collectionDocs, duplicateSuffixWrapper.getString("str"), hint,
                            result -> {
                                final JsonObject previousIdsMap = result.getJsonObject("idsMap");
                                final Map<String, Object> collectionIdsMap = new HashMap<>();
                                // Fill the ids maps
                                for (String key : previousIdsMap.getMap().keySet()) {
                                    String newId = previousIdsMap.getString(key);
                                    collectionIdsMap.put(key, newId);
                                    previousIdsMapCombined.put(key, newId);
                                }
                                insertPages(pagesByScrapbookOldId, collectionIdsMap).onSuccess(nbInsertedPages -> {
                                    previousIdsMapByCollection.put(mainResourceName, collectionIdsMap);
                                    collChain.complete(result);
                                    collDone.complete(result);
                                });
                            });
                };
                // Start importing collections
                importNextCollection.handle(null);
                collFuturesChain.add(collChain);
                collFutures.add(collDone);
            }

            final String mainResourceNameFinal = mainResourceName;

            // Fuse reports into a final one
            CompositeFuture.join(collFutures).setHandler(result -> {
                if (result.succeeded()) {
                    List<JsonObject> rapports = result.result().list();

                    int nbResources = 0;
                    int nbDuplicates = 0;
                    int nbErrors = 0;

                    Map<String, Integer> dupsPerCollection = new HashMap<>();

                    for (JsonObject rapWrapper : rapports) {
                        JsonObject rap = rapWrapper.getJsonObject("rapport");
                        Integer dups = Integer.parseInt(rap.getString("duplicatesNumber"));

                        nbResources += Integer.parseInt(rap.getString("resourcesNumber"));
                        nbDuplicates += dups;
                        nbErrors += Integer.parseInt(rap.getString("errorsNumber"));

                        dupsPerCollection.put(rapWrapper.getString("collection"), dups);
                    }

                    JsonObject idsMapObj = new JsonObject();
                    for (Map.Entry<String, Map<String, Object>> entry : previousIdsMapByCollection.entrySet())
                        idsMapObj.put(entry.getKey(), new JsonObject(entry.getValue()));

                    JsonObject finalRapport =
                            new JsonObject()
                                    .put("resourcesNumber", Integer.toString(nbResources))
                                    .put("duplicatesNumber", Integer.toString(nbDuplicates))
                                    .put("errorsNumber", Integer.toString(nbErrors))
                                    .put("resourcesIdsMap", idsMapObj)
                                    .put("duplicatesNumberMap", dupsPerCollection)
                                    .put("mainResourceName", mainResourceNameFinal);

                    handler.handle(finalRapport);
                }
                // Can't fail
            });
            }
        );
    }

    /**
     * Insert scrapbook pages and update the field pageOrder of their parents scrapbook
     * @param pagesByScrapbookOldId Pages to insert linked by their parent scrapbook's old id
     * @param oldIdtoNew A map from old to new id
     * @return The number if insert pages
     */
    private Future<Integer> insertPages(final Map<String, JsonArray> pagesByScrapbookOldId, final Map<String, Object> oldIdtoNew) {
        final JsonArray allPagesToSave = new JsonArray();
        final JsonArray scrapbookOperations = new JsonArray();
        for (Map.Entry<String, JsonArray> pagesAndScrapbookOldId : pagesByScrapbookOldId.entrySet()) {
            final String oldId = pagesAndScrapbookOldId.getKey();
            final String newScrapbookId = (String) oldIdtoNew.get(oldId);
            final JsonArray pages = pagesAndScrapbookOldId.getValue();
            final List<String> pagesId = new ArrayList<>();
            for (Object element : pages) {
                final String pageId = UUID.randomUUID().toString();
                final JsonObject page = (JsonObject) element;
                page.put("_id", pageId);
                page.put("scrapbook", new JsonObject()
                        .put("$ref", Scrapbook.SCRAPBOOK_COLLECTION)
                        .put("$id", newScrapbookId));
                pagesId.add(pageId);
            }
            allPagesToSave.addAll(pages);
            scrapbookOperations.add(createUpdatePageOrderOperation(pagesId, newScrapbookId));
        }
        final Promise<Integer> pagesSavePromise = Promise.promise();
        final Promise<Integer> scrapbookUpdatePromise = Promise.promise();

        if (allPagesToSave.size() > 0) {
            mongo.insert(Scrapbook.SCRAPBOOK_PAGE_COLLECTION, allPagesToSave, event -> {
                if(isOk(event.body())) {
                    pagesSavePromise.complete(allPagesToSave.size());
                } else {
                    pagesSavePromise.fail(toErrorStr(event.body()));
                }
            });
        } else {
            pagesSavePromise.complete(0);
        }

        mongo.bulk(Scrapbook.SCRAPBOOK_COLLECTION, scrapbookOperations, event -> {
            if(isOk(event.body())) {
                scrapbookUpdatePromise.complete(scrapbookOperations.size());
            } else {
                scrapbookUpdatePromise.fail(toErrorStr(event.body()));
            }
        });
        return CompositeFuture.join(pagesSavePromise.future(), scrapbookUpdatePromise.future())
                .map(result -> result.resultAt(0));
    }

    private JsonObject createUpdatePageOrderOperation(final List<String> pagesId, final String newScrapbookId) {
        final JsonObject set = new MongoUpdateBuilder()
                .set("pageOrder", new JsonArray(pagesId)).build();
        return new JsonObject().put("operation", "update")
                .put("document", set)//
                .put("criteria", new JsonObject().put("_id", newScrapbookId));
    }

    /**
     * Remove the field "pages" from every scrapbook of the collection and store them in a map in which they
     * are associated to the id of the old scrapbook.
     * @param scrapbooks
     * @return
     */
    private Map<String, JsonArray> extractPagesByScrapbookOldIds(final List<JsonObject> scrapbooks) {
        final Map<String, JsonArray> pagesByOldSBId = new HashMap<>();
        for (JsonObject scrapbook : scrapbooks) {
            final String id = scrapbook.getString("_id");
            final JsonArray pages = scrapbook.containsKey("pages") ? scrapbook.getJsonArray("pages") : new JsonArray();
            final JsonArray migratedPages = migratePages(pages);
            pagesByOldSBId.put(id, migratedPages);
            scrapbook.remove("pages");
        }
        return pagesByOldSBId;
    }

    /**
     * Old versions of the scrapbook :
     * <ul>
     *     <li>can present themselves in an unordered manner, so we have to reorder them by their "index" field</li>
     *     <li>contain a blank first page which has to be removed</li>
     * </ul>
     * @param pages Pages of the (potentially old) scrapbook to import
     * @return Pages in the current format
     */
    private JsonArray migratePages(final JsonArray pages) {
        final JsonArray migratedPages;
        if(pages == null) {
            migratedPages = null;
        } else {
            final JsonArray pagesWithoutCover = removeCoverPage(pages);
            final boolean needReorder = pagesWithoutCover.stream()
                    .map(page -> (JsonObject) page)
                    .allMatch(page -> page.containsKey("index"));
            if(needReorder) {
                migratedPages = new JsonArray(
                        pagesWithoutCover.stream()
                                .map(page -> (JsonObject) page)
                                .sorted(Comparator.comparingInt(p -> p.getInteger("index", 0)))
                                .collect(Collectors.toList())
                );
            } else {
                migratedPages = pagesWithoutCover;
            }
            for (Object elt : migratedPages) {
                final JsonObject page = (JsonObject) elt;
                if(!page.containsKey("version")) {
                    page.put("version", 0);
                }
            }
        }
        return migratedPages;
    }

    /**
     * Remove the page whose index is 0 if it has no content or the page without index if it has no content
     * and all other pages have an index field.
     * @param pages The scrapbook pages
     * @return The same pages but without the cover page if there was one
     */
    private JsonArray removeCoverPage(final JsonArray pages) {
        int firstIndexOfPageWithoutIndexField = -1;
        int i = 0;
        int nbPagesWithoutIndex = 0;
        for (Object elt : pages) {
            final JsonObject page = (JsonObject) elt;
            if(page != null && (!page.containsKey("index") || page.getInteger("index") == 0)) {
                nbPagesWithoutIndex ++;
                final JsonArray pageLayers = page.getJsonArray("layers");
                if(firstIndexOfPageWithoutIndexField < 0 && (pageLayers == null || pageLayers.isEmpty())) {
                    firstIndexOfPageWithoutIndexField = i;
                }
            }
            i++;
        }
        // we could have pages without index and with layer causing ArrayOutOfBoundException because nbPagesWithoutIndex=-1
        if(nbPagesWithoutIndex == 1 && -1 < firstIndexOfPageWithoutIndexField && firstIndexOfPageWithoutIndexField < pages.size()) {
            pages.remove(firstIndexOfPageWithoutIndexField);
        }
        return pages;
    }
}
