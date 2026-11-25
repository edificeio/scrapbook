package fr.wseduc.scrapbook.controllers;

import com.fasterxml.jackson.core.type.TypeReference;
import fr.wseduc.mongodb.MongoDb;
import fr.wseduc.mongodb.MongoQueryBuilder;
import fr.wseduc.rs.Delete;
import fr.wseduc.rs.Get;
import fr.wseduc.rs.Post;
import fr.wseduc.rs.Put;
import fr.wseduc.scrapbook.Scrapbook;
import fr.wseduc.scrapbook.explorer.ScrapbookExplorerPlugin;
import fr.wseduc.scrapbook.services.ExportService;
import fr.wseduc.scrapbook.services.ScrapbookService;
import fr.wseduc.scrapbook.to.*;
import fr.wseduc.security.ActionType;
import fr.wseduc.security.SecuredAction;
import fr.wseduc.webutils.Either;
import fr.wseduc.webutils.I18n;
import fr.wseduc.webutils.http.Renders;
import fr.wseduc.webutils.request.RequestUtils;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.entcore.common.events.EventHelper;
import org.entcore.common.events.EventStore;
import org.entcore.common.events.EventStoreFactory;
import org.entcore.common.mongodb.MongoDbControllerHelper;
import org.entcore.common.neo4j.Neo;
import org.entcore.common.notification.TimelineHelper;
import org.entcore.common.storage.Storage;
import org.entcore.common.user.UserInfos;
import org.entcore.common.user.UserUtils;
import org.entcore.common.utils.StringUtils;
import org.vertx.java.core.http.RouteMatcher;

import java.io.File;
import java.util.*;

import static com.mongodb.client.model.Filters.*;
import static io.vertx.core.CompositeFuture.all;
import static org.entcore.common.http.response.DefaultResponseHandler.arrayResponseHandler;
import static org.entcore.common.http.response.DefaultResponseHandler.defaultResponseHandler;
import static org.entcore.common.user.UserUtils.getUserInfos;

public class ScrapbookController extends MongoDbControllerHelper {
	static final String RESOURCE_NAME = "scrapbook";
	//Computation service
	private final ScrapbookService scrapbookService;
	private final ExportService exportService;
	private Storage storage;
	private EventHelper eventHelper;

	//Permissions
	public static final String
		read_only 			= "scrapbook.view",
		modify 				= "scrapbook.create",
		print				= "scrapbook.print",
		manage_ressource	= "scrapbook.manager",
		contrib_ressource	= "scrapbook.contrib",
		view_ressource		= "scrapbook.read",
		publish      		= "scrapbook.publish",
		export_html			= "scrapbook.exportHtml";

	public ScrapbookController(String collection, final ScrapbookService scrapbookService, final ExportService exportService, final Storage storage, Vertx vertx) {
		super(collection);
		this.scrapbookService = scrapbookService;
		this.exportService = exportService;
		this.storage = storage;
		final EventStore eventStore = EventStoreFactory.getFactory().getEventStore(Scrapbook.class.getSimpleName());
		this.eventHelper = new EventHelper(eventStore);
	}

	public void init(Vertx vertx, JsonObject config, RouteMatcher rm,
					 Map<String, fr.wseduc.webutils.security.SecuredAction> securedActions) {
		super.init(vertx, config, rm, securedActions);
		final ScrapbookExplorerPlugin plugin = scrapbookService.getPlugin();
		this.shareService = plugin.createShareService(ScrapbookService.getGroupedActions(securedActions.values()));
	}

	//BASIC VIEWS
	@Get("")
	@SecuredAction(read_only)
	public void view(HttpServerRequest request) {
		final String view = request.params().get("view");
		if("home".equals(view)){
			renderView(request, new JsonObject(), "scrapbook-explorer.html", null);
		}else if("resource".equals(view)){
			// force new ui
			renderView(request, new JsonObject(), "scrapbook-explorer.html", null);
		}else {
			// use old ui by default for routing
			renderView(request);
		}
		eventHelper.onAccess(request);
	}

	@Get("/print")
	@SecuredAction(print)
	public void print(HttpServerRequest request) {
		renderView(request);
	}

	@Get("/exportHtml/:resourceId")
	@SecuredAction(export_html)
	public void exportHtml(HttpServerRequest request) {
		UserUtils.getUserInfos(eb, request, userInfos -> {
			if (userInfos == null) {
				unauthorized(request, "invalid.user");
				return;
			}

			final String resourceId = request.params().get("resourceId");
			// The JSON file containing information of the export is named with the scrapbook name,
			// so we need to get scrapbook name to read file
			scrapbookService.getScrapbook(resourceId, getScrapbookEvent -> {
				if (getScrapbookEvent.isRight()) {
					// Get scrapbook name for export path
					String scrapbookName = getScrapbookEvent.right().getValue().getString("title");
					if (scrapbookName == null) {
						scrapbookName = getScrapbookEvent.right().getValue().getString("name");
					}
					// replace forbidden characters from scrapbookname
					final String escapedScrapbookName = StringUtils.replaceForbiddenCharacters(scrapbookName);
					final String exportPath = config.getString("export-path", System.getProperty("java.io.tmpdir")) + File.separator + UUID.randomUUID().toString();

					// Export will generate a ZIP file with:
					// - a data.js file containing information,
					// - a "Documents" folder containing medias
					// - an index.html file to read everything in the browser
					this.exportService.exportHtml(resourceId, escapedScrapbookName, exportPath, userInfos, I18n.acceptLanguage(request), getHost(request))
							.onSuccess(exportEvent -> {
								final String zipPath = exportEvent.getPath();

								// Prepare response to attach ZIP file
								final HttpServerResponse resp = request.response();
								resp.putHeader("Content-Type", "application/zip");
								resp.putHeader("Content-Disposition", "attachment; filename=\"" + escapedScrapbookName + ".zip\"");

								resp.sendFile(zipPath, sendEvent -> {
									if (sendEvent.succeeded() && request.response().getStatusCode() == 200) {
										this.vertx.fileSystem().delete(zipPath, deleteZipEvent -> {
											if (deleteZipEvent.failed()) {
												log.error("Error deleting zip file: " + zipPath + ". Error: " + deleteZipEvent.cause());
											}
										});
										this.vertx.fileSystem().deleteRecursive(exportPath, true, deleteEvent -> {
											if (deleteEvent.failed()) {
												log.error("Error deleting folder: " + exportPath + ". Error: " + deleteEvent.cause());
											}
										});
									} else {
										log.error("Error sending Zip file: " + sendEvent.cause());
										renderError(request, new JsonObject().put("error", "Error sending Zip file: " + sendEvent.cause()));
										return;
									}
								});
							})
							.onFailure(event -> {
								log.error("Error exportHtml: " + event.getMessage());
								renderError(request, new JsonObject().put("error", event.getMessage()));
								return;
							});
				} else {
					log.error("No scrapbook found with id: " + resourceId);
					renderError(request, new JsonObject().put("error", "No scrapbook found with id: " + resourceId));
					return;
				}
			});
		});
	}

	//////////////
	//// CRUD ////
	//////////////

	/**
	 * Creates a new blank scrapbook, relying on the title, the subtitle and the icon.
	 * @param request Incoming request
	 */
	@Post("")
	@SecuredAction(modify)
	public void createScrapbook(final HttpServerRequest request) {
		UserUtils.getUserInfos(eb, request, new Handler<UserInfos>() {
			public void handle(final UserInfos user) {
				if (user != null) {
					RequestUtils.bodyToJson(request, pathPrefix + "create", new Handler<JsonObject>() {
						public void handle(JsonObject data) {
							final Handler<Either<String, JsonObject>> handler = defaultResponseHandler(request);
							scrapbookService.createScrapbook(user, data, eventHelper.onCreateResource(request, RESOURCE_NAME, handler));
						}
					});
				}
			}
		});
	}

	/**
	 * Copy a given scrapbook
	 * @param request Incoming request
	 */
	@Post("/copy/:id")
	@SecuredAction(value = view_ressource, type = ActionType.RESOURCE)
	public void copyScrapbook(final HttpServerRequest request) {
		UserUtils.getUserInfos(eb, request, new Handler<UserInfos>() {
			public void handle(final UserInfos user) {
				if (user != null) {
					RequestUtils.bodyToJson(request, new Handler<JsonObject>() {
						public void handle(JsonObject data) {
							scrapbookService.copyScrapbook(user, data, defaultResponseHandler(request));
						}
					});
				}
				else
					unauthorized(request);
			}
		});
	}

	/**
	 * Returns the data associated with a scrapbook.
	 * @param request Incoming request containing the notebook id.
	 */
	@Get("/get/:id")
	@SecuredAction(value = view_ressource, type = ActionType.RESOURCE)
	public void getScrapbook(final HttpServerRequest request) {
		scrapbookService.getScrapbook(request.params().get("id"), defaultResponseHandler(request));
	}

	/**
	 * Lists every scrapbook associated with the user.
	 * @param request Incoming request
	 */
	@Get("/list/:folder")
	@SecuredAction(value = read_only, type = ActionType.AUTHENTICATED)
	public void listScrapbooks(final HttpServerRequest request) {
		final String folder = request.params().get("folder");
		UserUtils.getUserInfos(eb, request, new Handler<UserInfos>() {
			public void handle(final UserInfos user) {
				if (user != null && folder != null) {
					Handler<Either<String, JsonArray>> handler = arrayResponseHandler(request);
					scrapbookService.listScrapbooks(user, folder, handler);
				}
			}
		});
	}

	/**
	 * Updates a single scrapbook given its id, and new values for the title / thumbnail.
	 * @param request Incoming request
	 */
	@Put("/:id")
	@SecuredAction(value = contrib_ressource, type = ActionType.RESOURCE)
	public void updateScrapbook(final HttpServerRequest request) {
		final String scrapbookId = request.params().get("id");
		final TimelineHelper notificationHelper = this.notification;
		UserUtils.getAuthenticatedUserInfos(eb, request)
				.onSuccess(user -> {
					RequestUtils.bodyToJson(request, pathPrefix + "update", new Handler<JsonObject>() {
						public void handle(final JsonObject data) {
							scrapbookService.getScrapbook(scrapbookId, new Handler<Either<String,JsonObject>>() {
								public void handle(Either<String, JsonObject> event) {
									if(event.isLeft()){
										defaultResponseHandler(request).handle(event);
										return;
									}

									final JsonObject scrapbook = event.right().getValue();

									final Object modified = scrapbook.getValue("modified", 0L);
									final Date lastUpdate;
									if(modified instanceof Long) {
										lastUpdate = new Date((long)modified);
									} else {
										lastUpdate = MongoDb.parseIsoDate((JsonObject) modified);
									}
									final Calendar lastUpdateCal = Calendar.getInstance();
									lastUpdateCal.setTime(lastUpdate);

									final Calendar today = Calendar.getInstance();
									today.set(Calendar.HOUR_OF_DAY, 0);
									today.set(Calendar.MINUTE, 0);
									today.set(Calendar.SECOND, 0);
									today.set(Calendar.MILLISECOND, 0);

									scrapbookService.updateScrapbook(scrapbookId, user, data, new Handler<Either<String,JsonObject>>() {
										public void handle(Either<String, JsonObject> event) {
											if(event.isRight()){
												scrapbookService.notifyUpdate(scrapbook, scrapbook.getJsonObject("modified"), user, request);
											}
											defaultResponseHandler(request).handle(event);
										}
									});
								}
							});
						}
				}
				);
			})
				.onFailure(error -> {
					badRequest(request);
				});
	}

	/**
	 * Deletes a single scrapbook based on its id.
	 * @param request Incoming request
	 */
	@Delete("/:id")
	@SecuredAction(value = manage_ressource, type = ActionType.RESOURCE)
	public void deleteScrapbook(final HttpServerRequest request) {
		UserUtils.getUserInfos(eb, request, new Handler<UserInfos>() {
			public void handle(final UserInfos user) {
				if (user == null) {
					badRequest(request);
					return;
				}
				scrapbookService.deleteScrapbook(request.params().get("id"), user, defaultResponseHandler(request));
			}
		});
	}

	///////////////////
	//// TRASH BIN ////
	///////////////////

	/**
	 * Puts a scrapbook into the trash bin.
	 * @param request Client request containing the id of the notebook.
	 */
	@Put("/:id/trash")
	@SecuredAction(value = manage_ressource, type = ActionType.RESOURCE)
	public void trashScrapbooks(final HttpServerRequest request) {
		final String id = request.params().get("id");
		scrapbookService.trashScrapbook(id, defaultResponseHandler(request));
	}

	/**
	 * Recovers a scrapbook from the trash bin.
	 * @param request Client request containing the id of the notebook.
	 */
	@Put("/:id/recover")
	@SecuredAction(value = manage_ressource, type = ActionType.RESOURCE)
	public void recoverScrapbook(final HttpServerRequest request) {
		final String id = request.params().get("id");
		scrapbookService.recoverScrapbook(id, defaultResponseHandler(request));
	}

	/////////////////
	//// SHARING ////
	/////////////////

	@Get("/library")
	@SecuredAction(publish)
	public void publish(final HttpServerRequest request) {
		// This route is used to create publish Workflow right, nothing to do
		return;
	}
	/**
	 * Lists sharing rights.
	 * @param request Client request containing the id of the notebook.
	 */
	@Get("/share/json/:id")
	@SecuredAction(value = view_ressource, type = ActionType.RESOURCE)
	public void listRights(final HttpServerRequest request) {
		final String scrapbookId = request.params().get("id");
		if (scrapbookId == null || scrapbookId.trim().isEmpty()) {
			badRequest(request);
			return;
		}
		UserUtils.getAuthenticatedUserInfos(eb, request)
				.onSuccess(user -> shareService.shareInfos(user.getUserId(), scrapbookId, I18n.acceptLanguage(request),
									request.params().get("search"), defaultResponseHandler(request)));
	}

	/**
	 * Adds sharing rights.
	 * @param request Client request containing the id of the notebook.
	 */
	@Put("/share/json/:id")
	@SecuredAction(value = manage_ressource, type = ActionType.RESOURCE)
	public void addRights(final HttpServerRequest request) {
		UserUtils.getUserInfos(eb, request, new Handler<UserInfos>() {
			public void handle(UserInfos user) {
				if(user == null){
					badRequest(request);
					return;
				}

				JsonObject params = new JsonObject()
						.put("uri", "/userbook/annuaire#" + user.getUserId() + "#" + user.getType())
						.put("username", user.getUsername())
						.put("resourceUri", pathPrefix + "#/view-scrapbook/" + request.params().get("id"));

				shareJsonSubmit(request, "scrapbook.share", false, params, null);
			}
		});
	}

	/**
	 * Drops sharing rights.
	 * @param request Client request containing the id of the notebook.
	 */
	@Put("/share/remove/:id")
	@SecuredAction(value = manage_ressource, type = ActionType.RESOURCE)
	public void dropRights(final HttpServerRequest request) {
		final String scrapbookId = request.params().get("id");
		if (scrapbookId == null || scrapbookId.trim().isEmpty()) {
			badRequest(request);
			return;
		}

		request.setExpectMultipart(true);
		request.endHandler(new Handler<Void>() {
			@Override
			public void handle(Void v) {
				final List<String> actions = request.formAttributes().getAll("actions");
				final String groupId = request.formAttributes().get("groupId");
				final String userId = request.formAttributes().get("userId");
				if (groupId != null) {
					shareService.removeGroupShare(groupId, scrapbookId, actions, defaultResponseHandler(request));
				} else if (userId != null) {
					shareService.removeUserShare(userId, scrapbookId, actions, defaultResponseHandler(request));
				} else {
					badRequest(request);
				}
			}
		});
	}

	@Put("/share/resource/:id")
	@SecuredAction(value = manage_ressource, type = ActionType.RESOURCE)
	public void shareResource(final HttpServerRequest request) {
		UserUtils.getUserInfos(eb, request, new Handler<UserInfos>() {
			@Override
			public void handle(final UserInfos user) {
				if (user != null) {
					final String id = request.params().get("id");
					if(id == null || id.trim().isEmpty()) {
						badRequest(request, "invalid.id");
						return;
					}

					JsonObject params = new JsonObject()
							.put("uri", "/userbook/annuaire#" + user.getUserId() + "#" + user.getType())
							.put("username", user.getUsername())
							.put("resourceUri", pathPrefix + "#/view-scrapbook/" + request.params().get("id"));

					shareResource(request, "scrapbook.share", false, params, null);
				} else {
					unauthorized(request, "invalid.user");
				}
			}
		});
	}

	private void cleanFolders(String id, UserInfos user, List<String> recipientIds){
		//owner style keep the reference to the ressource
		JsonArray jsonRecipients = new JsonArray(recipientIds).add(user.getUserId());
		JsonObject query = MongoQueryBuilder.build(and(eq("ressourceIds", id), not(in("owner.userId", jsonRecipients))));
		JsonObject update = new JsonObject().put("$pull", new JsonObject().put("ressourceIds", new JsonObject().put("$nin",jsonRecipients)));
		mongo.update("scrapbookFolder", query, update, message -> {
			JsonObject body = message.body();
			if (!"ok".equals(body.getString("status"))) {
				String err = body.getString("error", body.getString("message", "unknown cleanFolder Error"));
				log.error("[cleanFolders] failed to clean folder because of: "+err);
			}
		});
	}

	public void doShareSucceed(HttpServerRequest request, String id, UserInfos user,JsonObject sharePayload, JsonObject result, boolean sendNotify){
		super.doShareSucceed(request, id, user, sharePayload, result, sendNotify);
		if(sharePayload!=null){
			Set<String> userIds = sharePayload.getJsonObject("users", new JsonObject()).getMap().keySet();
			Set<String> groupIds = sharePayload.getJsonObject("groups", new JsonObject()).getMap().keySet();
			UserUtils.getUserIdsForGroupIds(groupIds,user.getUserId(),this.eb, founded->{
				if(founded.succeeded()){
					List<String> userToKeep = new ArrayList<>(userIds);
					userToKeep.addAll(founded.result());
					cleanFolders(id, user, userToKeep);
				}else{
					log.error("[doShareSucceed] failed to found recipient because:",founded.cause());
				}
			});
		}
	}

	/**
	 * Retrieves the ordered list of pages of a scrapbook.
	 * @param request Request param: id -> string whose value is the id of the scrapbook whose pages we want
	 */
	@Get("/:id/pages")
	@SecuredAction(value = view_ressource, type = ActionType.RESOURCE)
	public void searchPages(HttpServerRequest request) {
		final String scrapbookId = request.params().get("id");
		UserUtils.getAuthenticatedUserInfos(eb, request).onSuccess(userInfos -> {
			final ScrapbookPageSearchRequest searchRequest = new ScrapbookPageSearchRequest(
					scrapbookId,
					RequestUtils.getIntParam("fromIndex", request),
					RequestUtils.getIntParam("toIndex", request),
					RequestUtils.getListOfStringsParam("pages", request));
			scrapbookService.getPages(searchRequest, userInfos)
					.onSuccess(page -> Renders.render(request, page))
					.onFailure(th -> handleWellKnownErrorOrRenderUnknownError(th, request));
		});
	}

	/**
	 * Saves the page order of the scrapbook.
	 * @param request
	 */
	@Post("/:id/pageOrder")
	@SecuredAction(value = contrib_ressource, type = ActionType.RESOURCE)
	public void savePageOrder(HttpServerRequest request) {
		final String scrapbookId = request.params().get("id");
		all(
			UserUtils.getAuthenticatedUserInfos(eb, request),
			RequestUtils.bodyToClass(request, new TypeReference<List<String>>(){})
		)
		.compose(userInfosAndBody -> {
			final UserInfos user = userInfosAndBody.resultAt(0);
			final List<String> pageOrder = userInfosAndBody.resultAt(1);
			return scrapbookService.savePageOrder(scrapbookId, pageOrder, user, request)
					.onSuccess(e -> Renders.render(request, new JsonObject().put("success", true), HttpResponseStatus.OK.code()))
					.onFailure(th -> renderError(request));
		});
	}

	/**
	 * Returns the details of a scrapbook page.
	 *
	 * Response body: {@see ScrapbookPageView}
	 * @param request
	 */
	@Get("/:id/pages/:scrapbookPageId")
	@SecuredAction(value = view_ressource, type = ActionType.RESOURCE)
	public void viewPage(HttpServerRequest request) {
		final String pageId = request.params().get("scrapbookPageId");
		UserUtils.getAuthenticatedUserInfos(eb, request).onSuccess(userInfos -> {
			scrapbookService.getPage(pageId, userInfos)
					.onSuccess(page -> Renders.render(request, page))
					.onFailure(th -> handleWellKnownErrorOrRenderUnknownError(th, request));
		});
	}

	/**
	 * Delete a page of a scrapbook
	 *
	 * Response body: {@see ScrapbookDeletePageResponse}
	 * @param request
	 */
	@Delete("/:id/pages/:scrapbookPageId")
	@SecuredAction(value = contrib_ressource, type = ActionType.RESOURCE)
	public void deletePage(HttpServerRequest request) {
		final String scrapbookId = request.params().get("id");
		final String pageId = request.params().get("scrapbookPageId");
		UserUtils.getUserInfos(eb, request, userInfos -> {
			scrapbookService.deleteScrapbookPage(scrapbookId, pageId, userInfos, request)
					.onSuccess(response -> Renders.render(request, response))
					.onFailure(th -> handleWellKnownErrorOrRenderUnknownError(th, request));
		});
	}

	/**
	 * Release the page lock that the caller obtained.
	 *
	 * Reponse body : {@see ScrapbookPageView} the released page (version and other fields may have changed).
	 *
	 * @param request
	 */
	@Post("/:id/pages/:scrapbookPageId/end-modification")
	@SecuredAction(value = contrib_ressource, type = ActionType.RESOURCE)
	public void endModification(HttpServerRequest request) {
		final String pageId = request.params().get("scrapbookPageId");
		final String tabId = request.params().get("tabid");
		final boolean force = "true".equals(request.params().get(("force")));
		UserUtils.getAuthenticatedUserInfos(eb, request).onSuccess(userInfos -> {
			scrapbookService.endModification(pageId, new ScrapbookService.UserTabinfos(userInfos, tabId, force))
					.onSuccess(page -> Renders.render(request, page))
					.onFailure(th -> handleWellKnownErrorOrRenderUnknownError(th, request));
		});
	}

	/**
	 * Release all the locks owned by the user for this scrapbook
	 *
	 * Reponse body : {@see ScrapbookPageView} the released page (version and other fields may have changed).
	 *
	 * @param request
	 */
	@Post("/:id/release-locks")
	@SecuredAction(value = contrib_ressource, type = ActionType.RESOURCE)
	public void releaseLocks(HttpServerRequest request) {
		final String scrapbookId = request.params().get("id");
		final String tabId = request.params().get("tabid");
		final boolean force = "true".equals(request.params().get(("force")));
		UserUtils.getAuthenticatedUserInfos(eb, request).onSuccess(userInfos -> {
			scrapbookService.releaseLocks(scrapbookId, new ScrapbookService.UserTabinfos(userInfos, tabId, force))
					.onSuccess(page -> Renders.render(request, new JsonObject().put("success", true)))
					.onFailure(th -> handleWellKnownErrorOrRenderUnknownError(th, request));
		});
	}

	/**
	 * Notify the server that a scrapbook page is still in use by the user who locked it.
	 *
	 * @param request HttpRequest coming from the user
	 */
	@Post("/:id/pages/:scrapbookPageId/keep-alive")
	@SecuredAction(value = contrib_ressource, type = ActionType.RESOURCE)
	public void keepAlive(HttpServerRequest request) {
		final String pageId = request.params().get("scrapbookPageId");
		final String tabId = request.params().get("tabid");
		final boolean force = "true".equals(request.params().get(("force")));
		UserUtils.getAuthenticatedUserInfos(eb, request).onSuccess(userInfos -> {
			scrapbookService.keepAlive(pageId, new ScrapbookService.UserTabinfos(userInfos, tabId, force))
					.onSuccess(status -> {
						if(status.isSuccess()) {
							Renders.render(request, status);
						} else {
							final int code;
							if (ScrapbookService.ErrorCodes.LOCK_NOT_OWNED.getCode().equals(status.getError()) || ScrapbookService.ErrorCodes.LOCK_NOT_OWNED_BYTAB.getCode().equals(status.getError())) {
								code = HttpResponseStatus.UNAUTHORIZED.code();
							} else if (ScrapbookService.ErrorCodes.NOT_LOCKED.getCode().equals(status.getError())) {
								code = HttpResponseStatus.BAD_REQUEST.code();
							} else if (ScrapbookService.ErrorCodes.LOCK_GONE.getCode().equals(status.getError())) {
								code = HttpResponseStatus.GONE.code();
							} else {
								code = HttpResponseStatus.INTERNAL_SERVER_ERROR.code();
							}
							render(request, status, code);
						}
					})
					.onFailure(th -> handleWellKnownErrorOrRenderUnknownError(th, request));
		});
	}

	/**
	 * Grant a lock to a user so the user can exclusively edit the page.
	 *
	 * @param request
	 */
	@Post("/:id/pages/:scrapbookPageId/start-modification")
	@SecuredAction(value = contrib_ressource, type = ActionType.RESOURCE)
	public void startPageModification(HttpServerRequest request) {
		Future.all(
			UserUtils.getAuthenticatedUserInfos(eb, request),
			RequestUtils.bodyToClass(request, Long.class, () -> 0L)
		)
		.onSuccess(userInfosAndBody -> {
			final UserInfos userInfos = userInfosAndBody.resultAt(0);
			final Long version = userInfosAndBody.resultAt(1);
			final AcquirePageLockRequest startModificationRequest = new AcquirePageLockRequest(
					request.params().get("id"),
					request.params().get("scrapbookPageId"),
					version);
			final String tabId = request.params().get("tabid");
			final boolean force = "true".equals(request.params().get(("force")));
			scrapbookService.startModification(startModificationRequest, new ScrapbookService.UserTabinfos(userInfos, tabId, force))
					.onSuccess(lockResponse -> {
						if(lockResponse.isSuccess()) {
							Renders.render(request, lockResponse);
						} else {
							final int code;
							final String errorCode = lockResponse.getError();
							final String errorMessage;
							if(ScrapbookService.ErrorCodes.WRONG_VERSION.getCode().equals(errorCode)) {
								code = HttpResponseStatus.BAD_REQUEST.code();
								errorMessage = "Please upgrade before locking";
							} else if(ScrapbookService.ErrorCodes.ALREADY_LOCKED.getCode().equals(errorCode)) {
								code = HttpResponseStatus.LOCKED.code();
								errorMessage = "Lock already owned by someone";
							} else if(ScrapbookService.ErrorCodes.LOCK_NOT_OWNED_BYTAB.getCode().equals(errorCode)) {
								code = HttpResponseStatus.LOCKED.code();
								errorMessage = "Lock already owned by another tab";
							} else {
								code = HttpResponseStatus.INTERNAL_SERVER_ERROR.code();
								errorMessage = "Internal server error";
							}
							// TODO change implementation
							renderError(request, JsonObject.mapFrom(lockResponse), code,  errorMessage);
						}
					})
					.onFailure(th -> handleWellKnownErrorOrRenderUnknownError(th, request));
		});
	}

	/**
	 * Update a page if the caller owns a lock to the page.
	 * @param request
	 */
	@Put("/:id/pages/:scrapbookPageId")
	@SecuredAction(value = contrib_ressource, type = ActionType.RESOURCE)
	public void updatePage(HttpServerRequest request) {
		all(
				UserUtils.getAuthenticatedUserInfos(eb, request),
				RequestUtils.bodyToClass(request, ScrapbookPageUpdateRequest.class)
		)
		.onSuccess(userInfosAndBody -> {
			final UserInfos user = userInfosAndBody.resultAt(0);
			final ScrapbookPageUpdateRequest body = userInfosAndBody.resultAt(1);
			final String scrapbookId = request.params().get("id");
			final String tabId = request.params().get("tabid");
			final String scrapbookPageId = request.params().get("scrapbookPageId");
			final boolean force = "true".equals(request.params().get(("force")));
			final ScrapbookService.UserTabinfos userTabinfos = new ScrapbookService.UserTabinfos(user, tabId, force);
			scrapbookService.updatePage(scrapbookId, scrapbookPageId, body, userTabinfos, request)
					.onSuccess(page -> Renders.render(request, page))
					.onFailure(th -> {
						final int code;
						final String errorCode = th.getMessage();
						final String errorMessage;
						if(ScrapbookService.ErrorCodes.WRONG_VERSION.getCode().equals(errorCode)) {
							code = HttpResponseStatus.BAD_REQUEST.code();
							errorMessage = "Please upgrade before locking";
						} else if(ScrapbookService.ErrorCodes.ALREADY_LOCKED.getCode().equals(errorCode)) {
							code = HttpResponseStatus.FORBIDDEN.code();
							errorMessage = "Lock already owned by someone";
						} else if(ScrapbookService.ErrorCodes.LOCK_NOT_OWNED.getCode().equals(errorCode)) {
							code = HttpResponseStatus.FORBIDDEN.code();
							errorMessage = "Page has to be locked before updating";
						} else if(ScrapbookService.ErrorCodes.LOCK_NOT_OWNED_BYTAB.getCode().equals(errorCode)) {
							code = HttpResponseStatus.FORBIDDEN.code();
							errorMessage = "Page should not be updated from 2 tabs";
						} else if (ScrapbookService.ErrorCodes.SCRAPBOOK_DELETED.getCode().equals(errorCode)) {
							code = HttpResponseStatus.GONE.code();
							errorMessage = errorCode;
						} else if (ScrapbookService.ErrorCodes.SCRAPBOOK_PAGE_NOT_FOUND.getCode().equals(errorCode)) {
							code = HttpResponseStatus.NOT_FOUND.code();
							errorMessage = errorCode;
						}  else {
							code = HttpResponseStatus.INTERNAL_SERVER_ERROR.code();
							errorMessage = "Internal server error";
						}
						renderError(request, new JsonObject().put("message", code), code,  errorMessage);
					});
		});
	}

	/**
	 * Creates a new page for the scrapbook at the specified position (or at the end if no position is specified).
	 * @param request
	 */
	@Post("/:id/pages")
	@SecuredAction(value = contrib_ressource, type = ActionType.RESOURCE)
	public void createPage(HttpServerRequest request) {
		final String scrapbookId = request.params().get("id");
		all(
			UserUtils.getAuthenticatedUserInfos(eb, request),
			RequestUtils.bodyToClass(request, ScrapbookPageCreationMetadata.class)
		)
		.compose(userInfosAndBody -> {
			final UserInfos userInfos = userInfosAndBody.resultAt(0);
			final ScrapbookPageCreationMetadata metadata = userInfosAndBody.resultAt(1);
			final ScrapbookPageCreationRequest creationRequest = new ScrapbookPageCreationRequest(scrapbookId, metadata);
			return scrapbookService.createPage(creationRequest, userInfos)
					.onSuccess(e -> Renders.render(request, e, HttpResponseStatus.CREATED.code()))
					.onFailure(th -> handleWellKnownErrorOrRenderUnknownError(th, request));
		});
	}

	private void handleWellKnownErrorOrRenderUnknownError(final Throwable th, final HttpServerRequest request) {
		final String errorCode = th.getMessage();
		if(errorCode == null) {
			renderError(request);
		} else {
			final JsonObject body = new JsonObject().put("success", false);
			if (ScrapbookService.ErrorCodes.SCRAPBOOK_DELETED.getCode().equals(errorCode)) {
				render(request, body.put("error", errorCode), HttpResponseStatus.GONE.code());
			} else if (ScrapbookService.ErrorCodes.SCRAPBOOK_PAGE_NOT_FOUND.getCode().equals(errorCode)) {
				render(request, body.put("error", errorCode), HttpResponseStatus.NOT_FOUND.code());
			} else {
				renderError(request);
			}
		}
	}

}
