package fr.wseduc.scrapbook.services;

import fr.wseduc.scrapbook.explorer.ScrapbookExplorerPlugin;
import fr.wseduc.scrapbook.to.*;
import fr.wseduc.webutils.Either;
import fr.wseduc.webutils.security.SecuredAction;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.entcore.common.user.UserInfos;

import java.util.*;

/**
 * Generic REST service for scrapbook backend handling.
 */
public interface ScrapbookService {
	static Map<String, List<String>> getGroupedActions(Collection<SecuredAction> actions) {
		List<String> managerActions = new ArrayList<>();
		if (actions != null) {
			for (SecuredAction a : actions) {
				if (a.getName() != null && "RESOURCE".equals(a.getType())
						&& "scrapbook.manager".equals(a.getDisplayName())) {
					managerActions.add(a.getName().replaceAll("\\.", "-"));
				}
			}
		}
		final Map<String, List<String>> groupedActions = new HashMap<>();
		groupedActions.put("manager", managerActions);
		return groupedActions;
	}

	ScrapbookExplorerPlugin getPlugin();

	//CRUD
		void createScrapbook(UserInfos user, JsonObject data, Handler<Either<String, JsonObject>> handler);
		void getScrapbook(String id, Handler<Either<String, JsonObject>> handler);
		void listScrapbooks(UserInfos user, String filter, Handler<Either<String, JsonArray>> handler);
		void updateScrapbook(String id,UserInfos user, JsonObject data, Handler<Either<String, JsonObject>> handler);
		void deleteScrapbook(String id, UserInfos user, Handler<Either<String, JsonObject>> handler);
		void copyScrapbook(UserInfos user, JsonObject data, Handler<Either<String, JsonObject>> handler);
		
		//TRASHBIN
		void trashScrapbook(String id, Handler<Either<String, JsonObject>> handler);
		void recoverScrapbook(String id, Handler<Either<String, JsonObject>> handler);

		//CRUD
		Future<ScrapbookPageView> createPage(final ScrapbookPageCreationRequest page, UserInfos user);
		Future<ScrapbookPageView> getPage(final String id, final UserInfos userInfos);

	Future<List<ScrapbookPageView>> getPages(final ScrapbookPageSearchRequest searchRequest, final UserInfos userInfos);

	Future<StartScrapbookPageModificationResponse> startModification(final AcquirePageLockRequest startModificationRequest, final UserTabinfos userInfos);

	Future<ScrapbookPageView> endModification(final String scrapbookPageId, UserTabinfos userTabinfos);

	Future<ScrapbookPageUpdateResponse> updatePage(final String scrapbookId, final String scrapbookPageId, final ScrapbookPageUpdateRequest updateRequest,
												   final UserTabinfos userTabInfos, HttpServerRequest request);

	Future<KeepAliveResponse> keepAlive(String pageId, UserTabinfos userTabinfos);

	Future<ScrapbookDeletePageResponse> deleteScrapbookPage(final String scrapbookId, final String pageId, UserInfos userInfos, HttpServerRequest request);

	Future savePageOrder(final String scrapbookId, final List<String> pageOrder, final UserInfos userInfos, final HttpServerRequest request);

	Future<Boolean> notifyUpdate(final JsonObject scrapbook,
										final JsonObject lastModified,
										final UserInfos modifier,
										final HttpServerRequest request);

    Future<Object> releaseLocks(final String scrapbookId, UserTabinfos userTabinfos);

    enum ErrorCodes {
		ACQUIRE_LOCK_FAILED("lock.acquire.failed"),
		WRONG_VERSION("page.wrong.version"),
		ALREADY_LOCKED("already.locked"),
		LOCK_GONE("lock.gone"),
		LOCK_NOT_OWNED("lock.not.owned"),
		LOCK_NOT_OWNED_BYTAB("lock.not.owned.bytab"),
		UPDATE_ERROR("update.error"),
		NOT_LOCKED("not.locked"),
		LOCK_UPDATE_ERROR("lock.update.error"),
		UNKNOWN_ERROR("unknown.error"),
		SCRAPBOOK_DELETED("scrapbook.deleted"),
		SCRAPBOOK_PAGE_NOT_FOUND("scrapbook.page.not.found");

		private final String code;

		ErrorCodes(String code) {
			this.code = code;
		}

        public static Optional<ErrorCodes> fromCode(String message) {
			for (ErrorCodes value : values()) {
				if(value.code.equals(message)) {
					return Optional.of(value);
				}
			}
			return Optional.empty();
        }

        public String getCode() {
			return code;
		}
	}

	class UserTabinfos {
		private final UserInfos userInfos;
		private final String tabId;
		private final boolean force;
		public UserTabinfos(UserInfos userInfos, String tabId, boolean force) {
			this.userInfos = userInfos;
			this.tabId = tabId;
			this.force = force;
		}

		public UserInfos getUserInfos() {
			return userInfos;
		}

		public String getTabId() {
			return tabId;
		}

		public boolean isForce() { return force; }
	}
}
