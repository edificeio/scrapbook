import { mainController } from "./controllers/main";
import { scrapbookController } from "./controllers/scrapbook";
import { ng, routes } from "entcore";

import * as directives from "./directives";
import { LibraryServiceProvider } from "entcore/types/src/ts/library/library.service";
import { IdAndLibraryResourceInformation } from "entcore/types/src/ts/library/library.types";
import { ScrapBook } from "./model";

const URL = new URLSearchParams(location.search);
const HAS_VIEW = URL.has("view");

ng.configs.push(
  ng.config([
    "libraryServiceProvider",
    function (libraryServiceProvider: LibraryServiceProvider<ScrapBook>) {
      libraryServiceProvider.setInvokableResourceInformationGetterFromResource(
        function () {
          return function (
            resource: ScrapBook
          ): IdAndLibraryResourceInformation {
            return {
              id: resource._id,
              resourceInformation: {
                title: resource.title,
                cover: resource.icon,
                application: "ScrapBook",
                pdfUri: `/scrapbook/print#/print-scrapbook/${resource._id}`,
              },
            };
          };
        }
      );
    },
  ])
);

function redirectToReact() {
  if (!HAS_VIEW && window.location.pathname !== "/scrapbook/print/scrapbook") {
    window.location.replace("/scrapbook?view=home");
  }
}

routes.define(function ($routeProvider) {
  $routeProvider
    .when("/print-scrapbook/:scrapbookId", {
      action: "printScrapbook",
    })
    .when("/view-scrapbook/:scrapbookId", {
      action: "viewScrapbook",
    })
    .when("/create-scrapbook", {
      action: "createScrapbook",
    })
    .when("/edit-scrapbook/:scrapbookId", {
      action: "editScrapbook",
    })
    .otherwise({
      action: HAS_VIEW && "includedView",
      redirectTo: redirectToReact,
    });
});

ng.controllers.push(mainController, scrapbookController);

for (let directive in directives) {
  ng.directives.push(directives[directive]);
}
