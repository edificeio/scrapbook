package fr.wseduc.scrapbook.services.impl;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.mongodb.DBObject;
import com.mongodb.client.model.Filters;
import fr.wseduc.mongodb.MongoDb;
import fr.wseduc.mongodb.MongoQueryBuilder;
import fr.wseduc.mongodb.MongoUpdateBuilder;
import fr.wseduc.scrapbook.Scrapbook;
import fr.wseduc.scrapbook.explorer.PagesExplorerPlugin;
import fr.wseduc.scrapbook.explorer.ScrapbookExplorerPlugin;
import fr.wseduc.scrapbook.services.ScrapbookMetricsRecorder;
import fr.wseduc.scrapbook.services.ScrapbookMetricsRecorderFactory;
import fr.wseduc.scrapbook.services.ScrapbookService;
import fr.wseduc.scrapbook.to.*;
import fr.wseduc.webutils.Either;
import fr.wseduc.webutils.Server;
import fr.wseduc.webutils.Utils;
import io.vertx.core.*;
import io.vertx.core.eventbus.EventBus;
import io.vertx.core.eventbus.Message;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.core.logging.Logger;
import io.vertx.core.logging.LoggerFactory;
import org.apache.commons.lang3.StringUtils;
import org.bson.conversions.Bson;
import org.entcore.broker.api.dto.resources.ResourcesDeletedDTO;
import org.entcore.broker.api.publisher.BrokerPublisherFactory;
import org.entcore.broker.api.utils.AddressParameter;
import org.entcore.broker.proxy.ResourceBrokerPublisher;
import org.entcore.common.explorer.ExplorerMessage;
import org.entcore.common.explorer.IdAndVersion;
import org.entcore.common.explorer.IngestJobState;
import org.entcore.common.explorer.impl.ExplorerPlugin;
import org.entcore.common.mongodb.MongoDbResult;
import org.entcore.common.notification.TimelineHelper;
import org.entcore.common.service.impl.MongoDbCrudService;
import org.entcore.common.user.UserInfos;
import org.entcore.common.user.UserUtils;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.mongodb.client.model.Filters.*;
import static fr.wseduc.mongodb.MongoDb.*;
import static fr.wseduc.scrapbook.Scrapbook.SCRAPBOOK_COLLECTION;
import static fr.wseduc.scrapbook.Scrapbook.SCRAPBOOK_PAGE_COLLECTION;
import static fr.wseduc.scrapbook.services.ScrapbookService.ErrorCodes.ACQUIRE_LOCK_FAILED;
import static fr.wseduc.scrapbook.services.ScrapbookService.ErrorCodes.ALREADY_LOCKED;
import static io.vertx.core.Future.failedFuture;
import static io.vertx.core.Future.succeededFuture;
import static java.lang.System.currentTimeMillis;
import static java.util.Collections.emptyList;
import static java.util.stream.Collectors.toList;

/**
 * MongoDB implementation of the scrapbook REST service.
 * Methods are self-explanatory. (CRUD)
 */
public class ScrapbookServiceMongoImpl extends MongoDbCrudService implements ScrapbookService {
	private final static Logger logger = LoggerFactory.getLogger(ScrapbookServiceMongoImpl.class);
	private final MongoDb mongo;
	private final EventBus eb;
	private final long lockDelay;
	private final long delayBetwenNotifications;
	private final ScrapbookMetricsRecorder metricsRecorder;
	private final String pathPrefix;
	private final TimelineHelper notificationHelper;
	private  final ScrapbookExplorerPlugin scrapbookPlugin;
	private final PagesExplorerPlugin pagesExplorerPlugin;
	private final ResourceBrokerPublisher resourcePublisher;
	List<String> FIELDS = Arrays.asList("owner", "title", "name", "subTitle", "created", "modified", "trashed", "shared", "_id", "icon", "coverColor");
	List<String> REQUIREDFIELDS = Arrays.asList("title");

	public ScrapbookServiceMongoImpl(JsonObject config, Vertx vertx, final String pathPrefix, final TimelineHelper notification, final ScrapbookExplorerPlugin scrapbookPlugin, final PagesExplorerPlugin pagesExplorerPlugin) {
		super(Scrapbook.SCRAPBOOK_COLLECTION);
		this.mongo = MongoDb.getInstance();
		this.eb = Server.getEventBus(vertx);
		this.lockDelay = config.getLong("lock-delay", TimeUnit.MINUTES.toMillis(10));
		this.delayBetwenNotifications = config.getLong("notifications-delay", TimeUnit.MINUTES.toMillis(10));
		this.metricsRecorder = ScrapbookMetricsRecorderFactory.getRecorder();
		this.pathPrefix = pathPrefix;
		this.notificationHelper = notification;
		this.scrapbookPlugin = scrapbookPlugin;
		this.pagesExplorerPlugin = pagesExplorerPlugin;
		// Initialize resource publisher for deletion notifications
		this.resourcePublisher = BrokerPublisherFactory.create(
				ResourceBrokerPublisher.class,
				vertx,
				new AddressParameter("application", Scrapbook.APPLICATION)
		);
	}

	@Override
	public ScrapbookExplorerPlugin getPlugin() {
		return scrapbookPlugin;
	}

	@Override
	public void createScrapbook(UserInfos user, JsonObject data, Handler<Either<String, JsonObject>> handler) {
		final long version = currentTimeMillis();
		data.put("trashed", 0);
		data.put("name", data.getString("title"));
		JsonObject validJsonObject = Utils.validAndGet(data, FIELDS, REQUIREDFIELDS);
		validJsonObject.put("owner", new JsonObject()
				.put("userId", user.getUserId())
				.put("displayName", user.getUsername())
				.put("login", user.getLogin()));
		// get and remove folder field
		final Optional<Number> folderId = Optional.ofNullable(data.getNumber("folder"));
		data.remove("folder");
		scrapbookPlugin.setIngestJobStateAndVersion(validJsonObject, IngestJobState.TO_BE_SENT, version);
		scrapbookPlugin.create(user, validJsonObject, false, folderId)
				.onSuccess((result) -> {
					handler.handle(new Either.Right<>(data.put("_id", result)));
				})
				.onFailure(error -> {
					logger.error("Failed to create scrapbook: ", error);
					handler.handle(new Either.Left<>(error.getMessage()));
				});
	}

	@Override
	public void getScrapbook(String id, Handler<Either<String, JsonObject>> handler) {
		mongo.findOne(collection, MongoQueryBuilder.build(eq("_id", id)), MongoDbResult.validResultHandler(handler));
	}

	@Override
	public void listScrapbooks(UserInfos user, String folder, Handler<Either<String, JsonArray>> handler) {
		final Bson query;

		switch(folder) {
			case "all": {
				//owner
				final Bson owner = eq("owner.userId", user.getUserId());
				//shared
				final List<Bson> groups = new ArrayList<>();
				groups.add(eq("userId", user.getUserId()));
				for (String gpId : user.getGroupsIds()) {
					groups.add(eq("groupId", gpId));
				}
				final Bson sharedQuery = elemMatch("shared", or(groups));
				query = or(owner, sharedQuery);
				break;
			}
			case "listShared":
				final List<Bson> groups = new ArrayList<>();
				groups.add(eq("userId", user.getUserId()));
				for (String gpId : user.getGroupsIds()) {
					groups.add(eq("groupId", gpId));
				}
				query = elemMatch("shared", or(groups));
				break;
			case "listTrashed":
				query = and(eq("owner.userId", user.getUserId()), eq("trashed", 1));
				break;
			case "listOwner":
			default:
				query = and(eq("owner.userId", user.getUserId()), eq("trashed", 0));
				break;
		}

		JsonObject projection = new JsonObject();
		mongo.find(collection, MongoQueryBuilder.build(query), null, projection, MongoDbResult.validResultsHandler(handler));
	}

	@Override
	public void updateScrapbook(String id, UserInfos user, JsonObject data, Handler<Either<String, JsonObject>> handler) {
		final long version = currentTimeMillis();
		String icon = data.getString("icon");
		data.put("icon", icon == null ? "" : icon);
		if(data.containsKey("title"))
			data.put("name", data.getString("title"));

		JsonObject validJsonObject = Utils.validAndGet(data, FIELDS, REQUIREDFIELDS);
		scrapbookPlugin.setIngestJobStateAndVersion(data, IngestJobState.TO_BE_SENT, version);
		super.update(id, data, handlerResponse -> {
			if (handlerResponse.isLeft()) {
				logger.error("Failed to create scrapbook: ", handlerResponse.left());
				handler.handle(new Either.Left<>(handlerResponse.left().getValue()));
			} else {
				validJsonObject.put("_id", id);
				validJsonObject.put("updatedAt", currentTimeMillis());
				scrapbookPlugin.setVersion(validJsonObject, version);
				scrapbookPlugin.notifyUpsert(user, validJsonObject)
						.onSuccess((result) -> {
							handler.handle(new Either.Right<>(data));
						})
						.onFailure(error -> {
							logger.error("Failed to update scrapbook: ", error);
							handler.handle(new Either.Left<>(error.getMessage()));
						});
			}
		});
	}

	@Override
	public void deleteScrapbook(final String id, UserInfos user, Handler<Either<String, JsonObject>> handler) {
		final long now = currentTimeMillis();
		mongo.delete(SCRAPBOOK_PAGE_COLLECTION, new JsonObject().put("scrapbook.$id", id), event -> {
			final JsonObject body = event.body();
			if(MongoDb.isOk(body)) {
				// Notify resource deletion via broker and don't wait for completion
				final ResourcesDeletedDTO notification = ResourcesDeletedDTO.forSingleResource(id, Scrapbook.SCRAPBOOK_TYPE);
				resourcePublisher.notifyResourcesDeleted(notification);
				// Notify EUR for resource deletion via broker and wait for completion
				scrapbookPlugin.notifyDeleteById(user, new IdAndVersion(id, now)).onComplete(e-> {
					if (e.failed()) {
						logger.error("Failed to notify delete scrapbook: ", e.cause());
					}
					super.delete(id, handler);
				});
			} else {
				handler.handle(new Either.Left<>(MongoDb.toErrorStr(body)));
			}
		});
	}

	@Override
	public void copyScrapbook(UserInfos user, JsonObject data, Handler<Either<String, JsonObject>> handler) {
		createScrapbook(user, data, new Handler<Either<String, JsonObject>>() {
			@Override
			public void handle(Either<String, JsonObject> event) {
				if (event.isRight()) {
					Set<String> distinctIds = new HashSet<>();
					JsonObject j = new JsonObject()
							.put("action", "copyDocument")
							.put("user", new JsonObject().put("userId", user.getUserId()).put("userName", user.getUsername()))
							.put("ownerId", data.getString("ownerId"))
							.put("folder", "media-library")
							.put("protected", true);

					//Getting distinct ids
					if (data.getString("icon") != null && data.getString("icon").length() > 20)
						distinctIds.add(data.getString("icon").substring(20));
					for (Object p : data.getJsonArray("pages")){
						JsonObject page = ((JsonObject) p);
						if (page.getString("background") != null){
							distinctIds.add(page.getString("background").substring(20));
						}
						for (Object l : page.getJsonArray("layers")) {
							JsonObject layer = ((JsonObject) l);
							if (layer.getJsonObject("media").getString("src") != null && layer.getJsonObject("media").getString("src").contains("/workspace")) {
								distinctIds.add(layer.getJsonObject("media").getString("src").substring(20));
							}
						}
					}

					AtomicInteger remainingLayers = new AtomicInteger(distinctIds.size());
					HashMap<String, String> idsCorrel = new HashMap<>();
					distinctIds.forEach(resourceId -> {
						eb.request("org.entcore.workspace", j.copy().put("documentId", resourceId), (Handler<AsyncResult<Message<JsonObject>>>) res -> {
							if (res.succeeded()) {
								idsCorrel.put(resourceId, res.result().body().getString("_id"));
								if (remainingLayers.decrementAndGet() == 0) {

									//Replacement
									if (data.getString("icon") != null && data.getString("icon").length()>20)
										data.put("icon", "/workspace/document/" + idsCorrel.get(data.getString("icon").substring((20))));
									for (Object p : data.getJsonArray("pages")){
										JsonObject page = ((JsonObject) p);
										if (page.getString("background") != null){
											page.put("background", "/workspace/document/" + idsCorrel.get(page.getString("background").substring((20))));
										}
										for (Object l : page.getJsonArray("layers")) {
											JsonObject layer = ((JsonObject) l);
											if (layer.getJsonObject("media").getString("src") != null && layer.getJsonObject("media").getString("src").contains("/workspace")) {
												layer.getJsonObject("media").put("src", "/workspace/document/" + idsCorrel.get(layer.getJsonObject("media").getString("src").substring(20)));
											}
										}
									}

									updateScrapbook(event.right().getValue().getString("_id"), user, data, new Handler<Either<String, JsonObject>>() {
										@Override
										public void handle(Either<String, JsonObject> event1) {
											if (event.isRight())
												handler.handle(event1.right());
											else
												handler.handle(event1.left());
										}
									});
								}
							} else
								handler.handle(new Either.Left<>(res.cause().getMessage()));
						});
					});
					handler.handle(event.right());
				} else
					handler.handle(event.left());
			}
		});
	}

	@Override
	public void trashScrapbook(String id, Handler<Either<String, JsonObject>> handler) {
		final Bson query = eq("_id", id);
		MongoUpdateBuilder modifier = new MongoUpdateBuilder();
		modifier.set("trashed", 1)
				.set("modified", MongoDb.now())
				.unset("shared");

		mongo.update(collection, MongoQueryBuilder.build(query), modifier.build(), MongoDbResult.validActionResultHandler(handler));
	}

	@Override
	public void recoverScrapbook(String id, Handler<Either<String, JsonObject>> handler) {
		JsonObject data = new JsonObject();
		data.put("trashed", 0);
		super.update(id, data, handler);
	}

	@Override
	public Future<List<ScrapbookPageView>> getPages(ScrapbookPageSearchRequest searchRequest, UserInfos userInfos) {
		return findScrapbookById(searchRequest.getScrapbookId())
				.flatMap(this::filterTrashedScrapbook)
				.flatMap(scrapbook -> {
					final Future<List<ScrapbookPageView>> futurePages;
					final JsonArray pageOrder = scrapbook.getJsonArray("pageOrder");
					if(pageOrder == null) {
						futurePages = succeededFuture(emptyList());
					} else {
						final int nbPages = pageOrder.size();
						final int indexFrom;
						final Integer requestedFromIndex = searchRequest.getFromIndex();
						if(requestedFromIndex == null || requestedFromIndex < 0) {
							indexFrom = 0;
						} else {
							indexFrom = Math.max(requestedFromIndex, nbPages);
						}
						final int indexTo;
						final Integer requestedToIndex = searchRequest.getToIndex();
						if(requestedToIndex == null || requestedToIndex > nbPages) {
							indexTo = nbPages;
						} else {
							indexTo = Math.min(requestedToIndex, 0);
						}
						Stream<String> pagesId = pageOrder.stream().skip(indexFrom).limit(indexTo - indexFrom)
								.map(pageId -> (String) pageId);
						final List<String> requestedPagesId = searchRequest.getPagesId();
						if(requestedPagesId != null && !requestedPagesId.isEmpty()) {
							pagesId = pagesId.filter(requestedPagesId::contains);
						}
						final List<String> pages = pagesId.collect(toList());
						if(pages.isEmpty()) {
							futurePages = succeededFuture(emptyList());
						} else {
							futurePages = getPagesById(pages)
									.map(rawPages -> rawPages.stream().map(this::toPageView).collect(toList()));
						}
					}
					return futurePages;
				});
	}

	private Future<List<JsonObject>> getPagesById(final List<String> pagesId) {
		final Promise<List<JsonObject>> promise = Promise.promise();
		final JsonObject query = MongoQueryBuilder.build(in("_id", pagesId));
		mongo.find(SCRAPBOOK_PAGE_COLLECTION, query, MongoDbResult.validResultsHandler(handler -> {
			if(handler.isLeft()) {
				promise.fail(handler.left().getValue());
			} else {
				final Map<String, JsonObject> pageIdToPage = handler.right().getValue()
						.stream().collect(Collectors.toMap(page -> ((JsonObject)page).getString("_id"), page -> (JsonObject)page));
				final List<JsonObject> orderedPages = pagesId.stream()
						.map(pageIdToPage::get)
						.filter(Objects::nonNull)
						.collect(toList());
				promise.complete(orderedPages);
			}
		}));
		return promise.future();
	}

	@Override
	public Future<ScrapbookPageView> createPage(final ScrapbookPageCreationRequest pageCreationRequest, final UserInfos user) {
		final Promise<ScrapbookPageView> promise = Promise.promise();
		findScrapbookById(pageCreationRequest.getScrapbookId())
				.flatMap(this::filterTrashedScrapbook)
				.compose(scrapbook -> {
					final String pageId = UUID.randomUUID().toString();
					final JsonObject pageDocument = new JsonObject().put("_id", pageId);
					addParentRef("scrapbook", scrapbook, pageDocument);
					addOwnerRef(user, pageDocument);
					addCreationMetadata(pageDocument);
					populateModelFromView(pageCreationRequest.getPageData(), pageDocument);
					// TODO EUR - add state and version here
					return CompositeFuture.join(
							doCreatePage(pageDocument),
							insertPageAtPosition(pageId, pageCreationRequest.getPageData().getIndex(), scrapbook.getString("_id"), user)
					);
				})
				.compose(result -> {
						pagesExplorerPlugin.setIngestJobStateAndVersion(result.result().resultAt(0), IngestJobState.TO_BE_SENT, 1);
					final JsonObject page = result.resultAt(0);
					upsertPagePluginMethod(page.getString("_id"), user, page);
					return succeededFuture(result);
				})
				.onComplete(results -> {
					if(results.failed()) {
						logger.error("Could not insert page", results.cause());
						promise.fail(results.cause());
					} else {
						logger.info("New scrapbook page inserted successfully");
						promise.complete(toPageView(results.result().resultAt(0)));
					}
				});
		return promise.future();
	}

	private void populateModelFromView(ScrapbookPageCreationMetadata page, JsonObject pageDocument) {
		if(page != null) {
			pageDocument.put("background", page.getBackground());
			pageDocument.put("backgroundColor", page.getBackgroundColor());
			if(page.getLayers() != null) {
				pageDocument.put("layers", new JsonArray(page.getLayers().stream().map(JsonObject::mapFrom).collect(toList())));
			}
		}
	}

	private Future<Void> insertPageAtPosition(final String pageId, final Integer pageIndex, final String scrapbookId, final UserInfos userInfos) {
		final Promise<Void> promise = Promise.promise();
		final MongoUpdateBuilder modifier = createModifierBuilder(userInfos);
		if(pageIndex == null || pageIndex < 0) {
			modifier.push("pageOrder", pageId);
		} else {
			// pageIndex that comes from the request is 1-based while pageOrder is
			// a 0-based array so we need to substract 1 to pageIndex
			final int indexOfPageInPageOrder = Math.max(0, pageIndex - 1);
			modifier.push("pageOrder", pageId, indexOfPageInPageOrder);
		}
		// TODO EUR set ingest_job_state here
		final JsonObject scrapbookQuery = MongoQueryBuilder.build(eq("_id", scrapbookId));
		mongo.update(Scrapbook.SCRAPBOOK_COLLECTION, scrapbookQuery, modifier.build(), MongoDbResult.validResultHandler(result -> {
			if(result.isLeft()) {
				promise.fail(result.left().getValue());
			} else {
				promise.complete();
			}
		}));
		return promise.future();
	}

	private Future<JsonObject> doCreatePage(final JsonObject pageDocument) {
		final Promise<JsonObject> insertedPage = Promise.promise();
		mongo.insert(SCRAPBOOK_PAGE_COLLECTION, pageDocument, MongoDbResult.validResultHandler(result -> {
			if(result.isLeft()) {
				insertedPage.fail(result.left().getValue());
			} else {
				insertedPage.complete(pageDocument);
			}
		}));
		return insertedPage.future();
	}

	private Future<Void> upsertPagePluginMethod(String pageId, UserInfos user, JsonObject page) {
		final Promise<Void> promise = Promise.promise();
		final String scrapbookId = page.getJsonObject("scrapbook").getString("$id");

		pagesExplorerPlugin.notifyUpsert(scrapbookId, user, page).onComplete(e->{
			if(e.failed()){
				pagesExplorerPlugin.setIngestJobState(page, IngestJobState.SEND_KO);
				logger.error("Failed to notify upsert page: ", e.cause());
				promise.fail(e.cause());
			} else {
				pagesExplorerPlugin.setIngestJobState(page, IngestJobState.SENT);
				promise.complete();
			}
		});

		return promise.future();
	}

	private JsonObject addCreationMetadata(JsonObject pageDocument) {
		final JsonObject now = MongoDb.now();
		pageDocument.put("created", now)
				.put("modified", now)
				.put("version", 0);
		return pageDocument;
	}

	private JsonObject addOwnerRef(final UserInfos author, final JsonObject document) {
		final JsonObject owner = new JsonObject()
				.put("userId", author.getUserId())
				.put("username", author.getUsername())
				.put("login", author.getLogin());
		document.put("author", owner);
		return document;
	}

	private JsonObject addParentRef(String parentName, JsonObject parentDocument, JsonObject childDocument) {
		childDocument.put(parentName, getScrapbookRef(parentDocument));
		return childDocument;
	}

	private JsonObject getScrapbookRef(JsonObject scrapbook) {
		return new JsonObject()
				.put("$ref", Scrapbook.SCRAPBOOK_COLLECTION)
				.put("$id", scrapbook.getString("_id"));
	}

	private Future<JsonObject> filterTrashedScrapbook(final JsonObject scrapbookRawData) {
		final Promise<JsonObject> promise = Promise.promise();
		if(scrapbookRawData == null) {
			promise.fail(ErrorCodes.SCRAPBOOK_DELETED.getCode());
		} else if(scrapbookRawData.getInteger("trashed", 0) != 0) {
			promise.fail(ErrorCodes.SCRAPBOOK_DELETED.getCode());
		} else {
			promise.complete(scrapbookRawData);
		}
		return promise.future();
	}

	private Future<JsonObject> findScrapbookById(final String id) {
		final Promise<JsonObject> futureScrapbook = Promise.promise();
		getScrapbook(id, handler -> {
			if(handler.isLeft()) {
				futureScrapbook.fail(handler.left().getValue());
			} else {
				futureScrapbook.complete(handler.right().getValue());
			}
		});
		return futureScrapbook.future();
	}

	private Future<JsonObject> findScrapbookPageById(final String id) {
		final Promise<JsonObject> futureScrapbookPage = Promise.promise();
		mongo.findOne(SCRAPBOOK_PAGE_COLLECTION, MongoQueryBuilder.build(eq("_id", id)), MongoDbResult.validResultHandler(handler -> {
			if(handler.isLeft()) {
				futureScrapbookPage.fail(handler.left().getValue());
			} else if(!handler.right().getValue().containsKey("_id")) {
				futureScrapbookPage.fail(ErrorCodes.SCRAPBOOK_PAGE_NOT_FOUND.getCode());
			} else {
				futureScrapbookPage.complete(handler.right().getValue());
			}
		}));
		return futureScrapbookPage.future();
	}

	@Override
	public Future<ScrapbookPageView> getPage(final String id, final UserInfos userInfos) {
		return findScrapbookPageById(id)
				.flatMap(this::filterTrashedScrapbook)
				.map(this::toPageView);
	}

	@Override
	public Future<ScrapbookDeletePageResponse> deleteScrapbookPage(final String scrapbookId, final String pageId,
																   final UserInfos userInfos,
																   final HttpServerRequest request) {

		final Promise<ScrapbookDeletePageResponse> promise = Promise.promise();
		findScrapbookById(scrapbookId).onSuccess(scrapbook -> {
			final JsonObject modified = scrapbook.getJsonObject("modified");
			CompositeFuture.join(
					doDeleteScrapbookPageFromScrapbookPageOrder(scrapbookId, pageId, userInfos),
					doDeleteScrapbookPage(scrapbookId, pageId)
			)
			.compose(result -> {
				pagesExplorerPlugin.notifyUpsert(scrapbookId, userInfos, new JsonObject().put("_id", pageId).put("version", new Date().getTime()));
				return succeededFuture(result);
			})
			.onComplete(results -> {
				final ScrapbookDeletePageResponse response;
				if(results.succeeded()) {
					final ScrapbookPageOrderAndVersion scrapbookInformations = results.result().resultAt(0);
					final long version = scrapbookInformations.getVersion();
					final List<String> pageOrder = scrapbookInformations.getPageOrder();
					// TODO EUR publish
					response = ScrapbookDeletePageResponse.ok();
				} else {
					response = ScrapbookDeletePageResponse.error(ErrorCodes.UNKNOWN_ERROR);
				}
				promise.complete(response);
				this.notifyUpdate(scrapbook, modified, userInfos, request);
			});
		}).onFailure(promise::fail);
		return promise.future();
	}

	@Override
	public Future savePageOrder(final String scrapbookId,
								final List<String> pageOrder,
								final UserInfos user,
								final HttpServerRequest request) {
		final Promise<Void> promise = Promise.promise();
		findScrapbookById(scrapbookId).onSuccess(scrapbook -> {
			final JsonObject modified = scrapbook.getJsonObject("modified");
			final JsonObject scrapbookMatcher = createUntrashedScrapbookMatcherById(scrapbookId);
			final MongoUpdateBuilder modifier = createModifierBuilder(user)
					.set("pageOrder", pageOrder);
			final JsonObject scrapbookFields = new JsonObject().put("pageOrder", 1);
			mongo.findAndModify(SCRAPBOOK_COLLECTION, scrapbookMatcher, modifier.build(), null, scrapbookFields, message -> {
				final JsonObject body = message.body();
				if (isOk(body)) {
					logger.info("Scrapbook " + scrapbookId + " order has been modified");
					// TODO EUR use result to push modifications to explorer plugin
					promise.complete();
					this.notifyUpdate(scrapbook, modified, user, request);
				} else {
					logger.warn("Scrapbook page order could not be modified for scrapbook " + scrapbookId + " : " + body);
					promise.fail(toErrorStr(body));
				}
			});
		}).onFailure(promise::fail);
		return promise.future();
	}

	private Future<Void> doDeleteScrapbookPage(final String scrapbookId, final String pageId) {
		final Promise<Void> promise = Promise.promise();
		final JsonObject scrapbookMatcher = new JsonObject()
				.put("_id", pageId)
				.put("scrapbook.$id", scrapbookId);
		mongo.delete(SCRAPBOOK_PAGE_COLLECTION, scrapbookMatcher, message -> {
			final JsonObject body = message.body();
			if (isOk(body)) {
				// TODO check if there is no count to check
				promise.complete();
			} else {
				promise.fail(toErrorStr(body));
			}
		});
		return promise.future();
	}

	private Future<ScrapbookPageOrderAndVersion> doDeleteScrapbookPageFromScrapbookPageOrder(final String scrapbookId, final String pageId, final UserInfos userInfos) {
		final Promise<ScrapbookPageOrderAndVersion> promise = Promise.promise();
		final JsonObject scrapbookMatcher = new JsonObject().put("_id", scrapbookId);
		final MongoUpdateBuilder modifier = createModifierBuilder(userInfos)
				.pull("pageOrder", pageId);
		final JsonObject scrapbookFields = new JsonObject().put("pageOrder", 1);
		mongo.findAndModify(SCRAPBOOK_COLLECTION, scrapbookMatcher, modifier.build(), null, scrapbookFields, message -> {
			final JsonObject body = message.body();
			if (isOk(body)) {
				logger.info("Scrapbook page " + pageId + " deleted from scrapbook " + scrapbookId);
				final JsonObject result = body.getJsonObject("result");
				final ScrapbookPageOrderAndVersion info;
				if(result == null) {
					info = new ScrapbookPageOrderAndVersion(emptyList(), -1L);
				} else {
					info = result.mapTo(ScrapbookPageOrderAndVersion.class);
				}
				promise.complete(info);
			} else {
				logger.warn("Scrapbook page " + pageId + " could not be deleted from scrapbook " + scrapbookId + " : " + body);
				promise.fail(toErrorStr(body));
			}
		});
		return promise.future();
	}

	@Override
	public Future releaseLocks(final String scrapbookId, UserTabinfos userTabinfos) {
		return findScrapbookPagesLockedByUserByScrapbookId(scrapbookId, userTabinfos.getUserInfos())
				.compose(scrapbookPages -> {
					final List<Future> futureEndModifications = scrapbookPages.stream()
							// release locks only for mine
							.filter(objectPage -> {
								final JsonObject page = (JsonObject) objectPage;
								final JsonObject lock = page.getJsonObject("lock");
								return lock!=null && isUserLockOwner(lock, userTabinfos.getUserInfos()) && isTabLockOwner(lock, userTabinfos.getTabId(), userTabinfos.isForce());
							})
							.map(scrapbookPage -> doEndModification((JsonObject) scrapbookPage, userTabinfos))
							.collect(toList());
					return CompositeFuture.join(futureEndModifications);
				}).mapEmpty();
	}

	private Future<JsonArray> findScrapbookPagesLockedByUserByScrapbookId(String scrapbookId, UserInfos userInfos) {
		final Promise<JsonArray> futureScrapbookPages = Promise.promise();
		final JsonObject query = MongoQueryBuilder.build(
				and(eq("scrapbook.$id", scrapbookId),
						eq("lock.ownerId",userInfos.getUserId())
		));
		mongo.find(SCRAPBOOK_PAGE_COLLECTION, query, handler -> {
			final JsonObject body = handler.body();
			if(isOk(body)) {
				futureScrapbookPages.complete(body.getJsonArray("results"));
			} else {
				futureScrapbookPages.fail(toErrorStr(body));
			}
		});
		return futureScrapbookPages.future();
	}

	@Override
	public Future<ScrapbookPageView> endModification(final String scrapbookPageId, UserTabinfos userTabinfos) {
		return findScrapbookPageById(scrapbookPageId).compose(page -> doEndModification(page, userTabinfos)).map(this::toPageView);
	}

	private Future<JsonObject> doEndModification(final JsonObject page, final  UserTabinfos userTabInfos) {
		final Future<JsonObject> futureLockedPage;
		final JsonObject lock = page.getJsonObject("lock");
		if(lock == null) {
			logger.info("User asked to end modification on a page which doesn't have a lock");
			futureLockedPage = succeededFuture(page);
		} else if(isUserLockOwner(lock, userTabInfos.getUserInfos())) {
			if(isTabLockOwner(lock, userTabInfos.getTabId(), userTabInfos.isForce())){
				if (isLockExpired(lock)) {
					metricsRecorder.onEndModificationAfterLockExpired();
					logger.info("User asked to end modification on a page whose lock has expired but no one claimed it before so we will remove the lock.");
				}
				futureLockedPage = doUnlockPage(page, userTabInfos.getUserInfos());
			}else{
				logger.info("User tried to release a lock on a page locked by himself but in another tab");
				futureLockedPage = failedFuture(ErrorCodes.LOCK_NOT_OWNED_BYTAB.getCode());
			}
		} else {
			logger.info("User tried to release a lock on a page locked by someone else");
			futureLockedPage = failedFuture(ErrorCodes.LOCK_NOT_OWNED.getCode());
		}
		return futureLockedPage;
	}

	@Override
	public Future<KeepAliveResponse> keepAlive(final String scrapbookPageId, UserTabinfos userTabinfos) {
		return findScrapbookPageById(scrapbookPageId).compose(page -> {
			final Future<KeepAliveResponse> futureKeepAlive;
			final JsonObject lock = page.getJsonObject("lock");
			if(lock == null) {
				logger.info("User asked to keep a lock alive but the lock is not there");
				futureKeepAlive = succeededFuture(KeepAliveResponse.error(ErrorCodes.NOT_LOCKED));
			} else if(isUserLockOwner(lock, userTabinfos.getUserInfos())) {
				if(isTabLockOwner(lock, userTabinfos.getTabId(), userTabinfos.isForce())){
					final long keepAliveLifeSpan;
					final boolean lockExpired = isLockExpired(lock);
					if (lockExpired) {
						metricsRecorder.onKeepAliveOnExpiredLock();
						logger.info("User is reusing an expired lock");
						keepAliveLifeSpan = 0L;
					} else {
						keepAliveLifeSpan = getLockLifeSpan(lock);
					}
					metricsRecorder.onKeepAlive(keepAliveLifeSpan);
					futureKeepAlive = doKeepAlive(page, lockExpired, userTabinfos.getUserInfos(), userTabinfos.getTabId())
							.map(e -> KeepAliveResponse.ok())
							.otherwise(th -> {
								logger.error("An error occurred while trying to update page's lock", th);
								return KeepAliveResponse.error(ErrorCodes.LOCK_UPDATE_ERROR);
							});
				}else{
					logger.info("User tried to keep a lock on a page locked by himself but in another tab");
					futureKeepAlive = succeededFuture(KeepAliveResponse.error(ErrorCodes.LOCK_NOT_OWNED_BYTAB));
				}
			} else {
				logger.info("User tried to keep a lock alive on a page locked by someone else");
				futureKeepAlive = succeededFuture(KeepAliveResponse.error(ErrorCodes.LOCK_NOT_OWNED));
			}
			return futureKeepAlive;
		});
	}

	private Future<Void> doKeepAlive(final JsonObject page,
									 final boolean resetCreationTimestamp,
									 final UserInfos user, final String tabId) {
		final long now = currentTimeMillis();
		final Promise<Void> futureKeepAlive = Promise.promise();
		final String scrapbookPageId = page.getString("_id");
		final Bson query = and(
				eq("_id", scrapbookPageId),
				exists("lock"),
				eq("lock.ownerId", user.getUserId()),
				eq("lock.tabId", tabId)
			);
		final MongoUpdateBuilder modifier = new MongoUpdateBuilder()
				.set("lock.lastUsed", now);
		if(resetCreationTimestamp) {
			modifier.set("lock.created", now);
		}
		mongo.update(SCRAPBOOK_PAGE_COLLECTION, MongoQueryBuilder.build(query), modifier.build(),
				MongoDbResult.validActionResultHandler(handler -> {
					if(handler.isLeft()) {
						futureKeepAlive.fail(handler.left().getValue());
					} else {
						futureKeepAlive.complete();
						final JsonObject result = handler.right().getValue();
						if(result.getInteger("number", 0) <= 0) {
							metricsRecorder.onDataInconsistency();
							logger.warn("Inconsistency between replicaset data for scrapbook " + scrapbookPageId);
						}
					}
				}));
		return futureKeepAlive.future();
	}

	private Future<JsonObject> doUnlockPage(final JsonObject page, UserInfos userInfos) {
		final long lockLifeSpan = getLockLifeSpan(page.getJsonObject("lock"));
		metricsRecorder.onRemoveLock(lockLifeSpan);
		final String scrapbookPageId = page.getString("_id");
		final Promise<JsonObject> futurePage = Promise.promise();
		final Bson query = eq("_id", scrapbookPageId);
		final MongoUpdateBuilder modifier = createModifierBuilder(userInfos).unset("lock");
		mongo.update(SCRAPBOOK_PAGE_COLLECTION, MongoQueryBuilder.build(query), modifier.build(),
				MongoDbResult.validActionResultHandler(handler -> {
					if(handler.isLeft()) {
						futurePage.fail(handler.left().getValue());
					} else {
						findScrapbookPageById(scrapbookPageId).onComplete(e -> {
							if(e.succeeded()) {
								futurePage.complete(e.result());
							} else {
								futurePage.fail(e.cause());
							}
						});
					}
				}));
		return futurePage.future();
	}

	private long getLockLifeSpan(JsonObject lock) {
		final long now = currentTimeMillis();
		final long lockCreationTime = lock.getLong("created");
		return now - lockCreationTime;
	}

	@Override
	public Future<StartScrapbookPageModificationResponse> startModification(AcquirePageLockRequest startModificationRequest, UserTabinfos userTabInfos) {
		final String pageId = startModificationRequest.getPageId();
		final String tabId = userTabInfos.getTabId();
		final UserInfos userInfos = userTabInfos.getUserInfos();
		return findScrapbookPageById(pageId).compose(page -> {
			final Future<StartScrapbookPageModificationResponse> futureLockedPage;
			final JsonObject lock = page.getJsonObject("lock");
			if(page.getLong("version") > startModificationRequest.getVersion()) {
				futureLockedPage = succeededFuture(StartScrapbookPageModificationResponse.error(ErrorCodes.WRONG_VERSION, this.toPageView(page)));
			} else if(lock == null || StringUtils.isEmpty(lock.getString("ownerId"))) {
				// Nullity of "ownerId" is tested because in case of database inconsistency you may end up with a lock
				// with a timestamp but no ownerId
				futureLockedPage = attributeLockToUser(userTabInfos, page).map(lockedPage ->
						StartScrapbookPageModificationResponse.ok(this.toPageView(lockedPage))
				).otherwise(error ->
						ErrorCodes.fromCode(error.getMessage()).map(errorCode ->
										StartScrapbookPageModificationResponse.error(errorCode, this.toPageView(page)))
								.orElseGet(() -> StartScrapbookPageModificationResponse.error(ErrorCodes.UPDATE_ERROR))
				);
			} else if (isLockExpired(lock)) {
				metricsRecorder.onLockAutoRelease();
				futureLockedPage = attributeLockToUser(userTabInfos, page).map(lockedPage ->
						StartScrapbookPageModificationResponse.ok(this.toPageView(lockedPage))
				).otherwise(error ->
						ErrorCodes.fromCode(error.getMessage()).map(errorCode ->
										StartScrapbookPageModificationResponse.error(errorCode, this.toPageView(page)))
								.orElseGet(() -> StartScrapbookPageModificationResponse.error(ErrorCodes.UPDATE_ERROR))
				);
			} else if(isUserLockOwner(lock, userInfos)) {
				if(isTabLockOwner(lock, tabId, userTabInfos.isForce())){
					if(userTabInfos.isForce()){
						logger.info("User want to force create new lock");
						futureLockedPage = attributeLockToUser(userTabInfos, page).map(lockedPage ->
								StartScrapbookPageModificationResponse.ok(this.toPageView(lockedPage))
						).otherwise(error ->
								ErrorCodes.fromCode(error.getMessage()).map(errorCode ->
												StartScrapbookPageModificationResponse.error(errorCode, this.toPageView(page)))
										.orElseGet(() -> StartScrapbookPageModificationResponse.error(ErrorCodes.UPDATE_ERROR))
						);
					}else{
						logger.info("User tried to acquire same lock again");
						futureLockedPage = succeededFuture(StartScrapbookPageModificationResponse.ok(this.toPageView(page)));
					}
				}else{
					logger.info("User tried to acquire a lock on a page locked by himself but in another tab");
					futureLockedPage = succeededFuture(StartScrapbookPageModificationResponse.error(ErrorCodes.LOCK_NOT_OWNED_BYTAB, this.toPageView(page)));
				}
			} else {
				logger.info("User tried to acquire a lock on a page already locked");
				metricsRecorder.onLockDenied();
				futureLockedPage = succeededFuture(StartScrapbookPageModificationResponse.error(ALREADY_LOCKED, this.toPageView(page)));
			}
			return futureLockedPage;
		});
	}

	private Future<JsonObject> attributeLockToUser(final UserTabinfos userTabInfos, final JsonObject page) {
		final Promise<JsonObject> futureLockedPage = Promise.promise();
		final String tabId = userTabInfos.getTabId();
		final UserInfos userInfos = userTabInfos.getUserInfos();
		// The following variable used to be a long in vertx 3. However, while migrating to Vertx 4, the update did not
		// work anymore because it used "version" : { "$numberLong" : "0" } which was cast as a String.
		// Using an integer instead here solves the problems
		final int version = page.getInteger("version");
		final long newVersion = version + 1;
		long now = currentTimeMillis();
		final Lock lock = createLock(userInfos, now, tabId);
		final JsonObject rawLock = JsonObject.mapFrom(lock);
		final Bson query = and(
			eq("_id", page.getString("_id")),
			eq("version", version));
		final MongoUpdateBuilder modifier = new MongoUpdateBuilder();
		modifier.set("version", newVersion)
				.set("modified", MongoDb.now())
				.set("lock", rawLock);
		mongo.update(SCRAPBOOK_PAGE_COLLECTION, MongoQueryBuilder.build(query), modifier.build(), updateMessage -> {
			final JsonObject body = updateMessage.body();
			if(body.getString("status", "").equals("ok")) {
				if(body.getInteger("number") == 1) {
					page.put("lock", rawLock)
							.put("version", newVersion);
					futureLockedPage.complete(page);
				} else {
					metricsRecorder.onLockDenied();
					logger.error("Cannot set lock for page because version had already changed");
					futureLockedPage.fail(ErrorCodes.WRONG_VERSION.name());
				}
			} else {
				logger.error("Cannot set lock for page : " + body.getString("message"));
				futureLockedPage.fail(ACQUIRE_LOCK_FAILED.name());
			}
		});
		return futureLockedPage.future();
	}

	private Lock createLock(UserInfos userInfos, long now, String tabId) {
		return new Lock(
				userInfos.getUserId(),
				userInfos.getFirstName() + " " + userInfos.getLastName(),
				now, now, tabId);
	}

	private boolean isUserLockOwner(JsonObject lock, UserInfos userInfos) {
		return lock.getString("ownerId", "").equals(userInfos.getUserId());
	}

	private boolean isTabLockOwner(final JsonObject lock, final String tabId, final boolean force) {
		return force || lock.getString("tabId", "").equals(tabId);
	}

	private boolean isLockExpired(JsonObject lock) {
		final long now = currentTimeMillis();
		final long lastUsed = lock.getLong("lastUsed", now);
		return lastUsed + lockDelay < now;
	}

	private ScrapbookPageView toPageView(final JsonObject document) {
		if(document == null) {
			return null;
		}
		final JsonObject lock = document.getJsonObject("lock");
		if(lock != null && isLockExpired(lock)) {
			// Do not send lock information to the user if the lock has expired
			document.remove("lock");
		}
		return document.mapTo(ScrapbookPageView.class);
	}

	@Override
	public Future<ScrapbookPageUpdateResponse> updatePage(final String scrapbookId, final String scrapbookPageId,
														  final ScrapbookPageUpdateRequest updateRequest,
														  final UserTabinfos userTabinfos, HttpServerRequest request) {
 		final String tabId = userTabinfos.getTabId();
		final UserInfos userInfos = userTabinfos.getUserInfos();
		return findScrapbookById(scrapbookId)
				.compose(scrapbook ->  {
					final JsonObject lastModified = scrapbook.getJsonObject("modified");
					final Future<ScrapbookPageUpdateResponse> updatePageFuture;
					if(scrapbook.getInteger("trashed") == 1) {
						updatePageFuture = failedFuture(ErrorCodes.SCRAPBOOK_DELETED.getCode());
					} else {
						updatePageFuture = findScrapbookPageById(scrapbookPageId).compose(page -> {
							final Future<ScrapbookPageUpdateResponse> future;
							final JsonObject lock = page.getJsonObject("lock");
							if (lock == null && !updateRequest.isIgnoreLock()) {
								future = succeededFuture(ScrapbookPageUpdateResponse.error(ErrorCodes.LOCK_NOT_OWNED));
							} else if (isUserLockOwner(lock, userInfos) || updateRequest.isIgnoreLock()) {
								if(isTabLockOwner(lock, tabId, userTabinfos.isForce()) || updateRequest.isIgnoreLock()){
									final boolean recreateLock;
									if (isLockExpired(lock)) {
										recreateLock = true;
										metricsRecorder.onLockAutoRelease();
									} else {
										recreateLock = false;
									}
									final Promise<ScrapbookPageUpdateResponse> futurePromise = Promise.promise();
									this.doUpdateLockedPage(scrapbookId, scrapbookPageId, updateRequest, recreateLock, userInfos, tabId)
											.compose(updatedPage -> {
												pagesExplorerPlugin.setIngestJobStateAndVersion(updatedPage, IngestJobState.TO_BE_SENT, updateRequest.getVersion());
												upsertPagePluginMethod(updatedPage.getString("_id"), userTabinfos.getUserInfos(), updatedPage);
												return succeededFuture(updatedPage);
											})
											.onSuccess(pageData -> {
												futurePromise.complete(ScrapbookPageUpdateResponse.ok(toPageView(pageData)));
												this.notifyUpdate(scrapbook, lastModified, userInfos, request);
											})
											.onFailure(th -> {
												logger.error("Could not update scrapbook page", th);
												final ErrorCodes error = ErrorCodes.fromCode(th.getMessage()).orElse(ErrorCodes.UPDATE_ERROR);
												if(ErrorCodes.WRONG_VERSION.equals(error)) {
													findScrapbookPageById(scrapbookPageId)
															.onSuccess(actualPage -> futurePromise.complete(ScrapbookPageUpdateResponse.error(error, toPageView(actualPage))))
															.onFailure(futurePromise::fail);
												} else {
													futurePromise.complete(ScrapbookPageUpdateResponse.error(error));
												}
											});
									future = futurePromise.future();
								}else{
									logger.info("User tried to update a lock on a page locked by himself but in another tab");
									future = failedFuture(ErrorCodes.LOCK_NOT_OWNED_BYTAB.getCode());
								}
							} else {
								logger.warn("User tried to update a page without locking it");
								future = failedFuture(ErrorCodes.LOCK_NOT_OWNED.getCode());
							}
							return future;
						});
					}
					return updatePageFuture;
				});
	}

	public Future<Void> doNotifyUpdate(final JsonObject scrapbook,
									   final UserInfos modifier,
									   final HttpServerRequest request) {
		final String ownerId = scrapbook.getJsonObject("owner", new JsonObject()).getString("userId");
		final boolean isOwner = modifier.getUserId().equals(ownerId);
		final JsonArray sharedArray = scrapbook.getJsonArray("shared", new JsonArray());

		final List<String> recipients = new ArrayList<>();
		//Notify the owner of the change
		if (ownerId != null && !isOwner) {
			recipients.add(ownerId);
		}

		final JsonObject params = new JsonObject()
				.put("resourceUri", pathPrefix + "#/view-scrapbook/" + scrapbook.getString("_id", ""))
				.put("resourceName", scrapbook.getString("name", ""))
				.put("disableAntiFlood", false);

		final List<Future> recipientsNotifiers = new ArrayList<>();

		for (Object j : sharedArray) {
			final JsonObject json = (JsonObject) j;
			final String userId = json.getString("userId");
			//Check if the contributor is causing the change (don't notify)
			if (userId != null && !modifier.getUserId().equals(userId)) {
				recipients.add(userId);
			} else {
				final String groupId = json.getString("groupId");
				if (groupId != null) {
					final Promise<Void> promiseExpandGroup = Promise.promise();
					UserUtils.findUsersInProfilsGroups(groupId, eb, modifier.getUserId(), false, event -> {
						if (event != null) {
							for (Object o : event) {
								if (!(o instanceof JsonObject)) continue;
								JsonObject j1 = (JsonObject) o;
								String id = j1.getString("id");
								recipients.add(id);
							}
						}
						promiseExpandGroup.complete();
					});
					recipientsNotifiers.add(promiseExpandGroup.future());
				}
			}
		}
		final Promise<Void> promise = Promise.promise();
		CompositeFuture.all(recipientsNotifiers).onSuccess(results -> {
			promise.complete();
			notificationHelper.notifyTimeline(
					request,
					"scrapbook.modified",
					modifier,
					recipients,
					scrapbook.getString("_id", ""),
					params);
		}).onFailure(promise::fail);
		return promise.future();
	}

	public Future<Boolean> notifyUpdate(final JsonObject scrapbook,
										final JsonObject lastModified,
										final UserInfos modifier,
										final HttpServerRequest request) {
		if(shouldNotifyOfScrapbookUpdate(lastModified)) {
			return doNotifyUpdate(scrapbook, modifier, request).map(true);
		} else {
			return Future.succeededFuture(false);
		}
	}

	private boolean shouldNotifyOfScrapbookUpdate(JsonObject lastModified) {
		final boolean shouldNotify;
		if(lastModified == null) {
			shouldNotify = true;
		} else {
			final long lastModify = parseIsoDate(lastModified).getTime();
			shouldNotify = (currentTimeMillis() - lastModify) > delayBetwenNotifications;
		}
		return shouldNotify;
	}

	private Future<JsonObject> doUpdateLockedPage(final String scrapbookId,
												  final String scrapbookPageId,
												  final ScrapbookPageUpdateRequest updateRequest,
												  final boolean recreateLock,
												  final UserInfos userInfos,
												  final String tabId) {
		final long now = currentTimeMillis();
		final Promise<JsonObject> futurePage = Promise.promise();
		final Bson query = and(
				eq("_id", scrapbookPageId),
				eq("version", updateRequest.getVersion()));
		final MongoUpdateBuilder modifier = new MongoUpdateBuilder();
		modifier.set("modified", MongoDb.now());
		if(recreateLock) {
			modifier.set("lock", JsonObject.mapFrom(createLock(userInfos, now, tabId)));
		} else {
			modifier.set("lock.lastUsed", now);
		}
		modifier.set("background", updateRequest.getBackground());
		modifier.set("backgroundColor", updateRequest.getBackgroundColor());
		modifier.set("layers", new JsonArray(updateRequest.getLayers().stream().map(JsonObject::mapFrom).collect(toList())));
		modifier.inc("version", 1);
		final Promise<JsonObject> promiseScrapbookUpdate = Promise.promise();
		final Promise<JsonObject> promiseScrapbookPageUpdate = Promise.promise();
		mongo.update(SCRAPBOOK_PAGE_COLLECTION, MongoQueryBuilder.build(query), modifier.build(),
				MongoDbResult.validActionResultHandler(handler -> {
					if(handler.isLeft()) {
						promiseScrapbookPageUpdate.fail(handler.left().getValue());
					} else {
						final int nbDocUpdated = handler.right().getValue().getInteger("number", 0);
						if(nbDocUpdated == 1) {
							promiseScrapbookPageUpdate.complete(handler.right().getValue());
						} else {
							logger.info("User tried to update a scrapbook with an old version");
							promiseScrapbookPageUpdate.fail(ErrorCodes.WRONG_VERSION.getCode());
						}
					}
				}));
		mongo.update(SCRAPBOOK_COLLECTION, MongoQueryBuilder.build(eq("_id", scrapbookId)),
				createModifierBuilder(userInfos).build(), MongoDbResult.validActionResultHandler(handler -> {
					if(handler.isLeft()) {
						promiseScrapbookUpdate.fail(handler.left().getValue());
					} else {
						promiseScrapbookUpdate.complete(handler.right().getValue());
					}
				}));
		CompositeFuture.all(promiseScrapbookUpdate.future(), promiseScrapbookPageUpdate.future()).compose(results ->
				findScrapbookPageById(scrapbookPageId).onComplete(e -> {
					if(e.succeeded()) {
						futurePage.complete(e.result());
					} else {
						futurePage.fail(e.cause());
					}
				})
		).onFailure(futurePage::fail);
		return futurePage.future();
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private static class ScrapbookPageOrderAndVersion {
		private final List<String> pageOrder;
		private final long version;

		@JsonCreator
		private ScrapbookPageOrderAndVersion(@JsonProperty("pageOrder") final List<String> pageOrder,
											 @JsonProperty("version") final long version) {
			this.pageOrder = pageOrder;
			this.version = version;
		}

		public List<String> getPageOrder() {
			return pageOrder;
		}

		public long getVersion() {
			return version;
		}
	}

	private MongoUpdateBuilder createModifierBuilder(final UserInfos userInfos) {
		return new MongoUpdateBuilder()
				.inc("version", 1)
				.set("modified", MongoDb.now());
	}

	/**
	 * @param scrapbookId Id of the scrapbook to get
	 * @return A json obejct usable to match scrapbooks that were not deleted
	 */
	private JsonObject createUntrashedScrapbookMatcherById(String scrapbookId) {
		return new JsonObject()
				.put("_id", scrapbookId)
				.put("trashed", 0);
	}
}
