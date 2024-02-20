import { ng, ui, notify, workspace } from "entcore";
import { LayerModel } from "../controllers/commons";
import http from 'axios';

const workspaceService = workspace.v2.service;
/**
 * Editor text Layer component that handles an reference to its own LayerModel
 */

export interface EditorImageLayerScope {
    layer: LayerModel;
    removeLayer: (layer: LayerModel) => void;
    moveToTop: (layer: LayerModel) => void;
    // edit image
    editImage: () => void;
    // refreshImage(img: workspace.v2.models.Element)
    // fetch documents
    fetchDocuments: () => void;
    display: {
        editImage: boolean;
        editedImage: any;
        layerImage: LayerModel;
        resizeThickness?: number;
    }
    ratio?: number;
}

function createEventDirective($parse, $rootScope, $exceptionHandler, directiveName, eventName, forceAsync) {
    return {
        restrict: 'A',
        compile: function ($element, attr) {
            // NOTE:
            // We expose the powerful `$event` object on the scope that provides access to the Window,
            // etc. This is OK, because expressions are not sandboxed any more (and the expression
            // sandbox was never meant to be a security feature anyway).
            var fn = $parse(attr[directiveName]);
            return function ngEventHandler(scope, element) {
                element.on(eventName, function (event) {
                    var callback = function () {
                        fn(scope, { $event: event });
                    };

                    if (!$rootScope.$$phase) {
                        scope.$apply(callback);
                    } else if (forceAsync) {
                        scope.$evalAsync(callback);
                    } else {
                        try {
                            callback();
                        } catch (error) {
                            $exceptionHandler(error);
                        }
                    }
                });
            };
        }
    };
}

export const scrapbookEditorImageOnLoadDirective = ng.directive('ngLoad', ['$parse', '$rootScope', '$exceptionHandler', function($parse, $rootScope, $exceptionHandler) {
    return createEventDirective($parse, $rootScope, $exceptionHandler, 'ngLoad', 'load', false);
}])

export const scrapbookEditorImageLayerDirective = ng.directive('scrapbookEditorImageLayer', () => {
    return {
        restrict: 'E',
        scope: {
            layer: '=',
            removeLayer: '=',
            moveToTop: '=',
            display: '=',
        },
        controller: ["$scope", function ($scope) {
            $scope.$safeApply = function (fn?) {
                const phase = this.$root && this.$root.$$phase;
                if (phase == '$apply' || phase == '$digest') {
                    if (fn && (typeof (fn) === 'function')) {
                        fn();
                    }
                } else {
                    this.$apply(fn);
                }
            };

            $scope.onload = function (e: Event) {
                // Compute image ratio
                const imageElement: HTMLImageElement = e.target as HTMLImageElement;
                $scope.ratio = imageElement.naturalWidth / imageElement.naturalHeight;

                // Set max width / height if necessary
                if (!$scope.layer.w || !$scope.layer.h) {
                    const container = imageElement.closest('.drawing-zone') as Element;

                    const widthOverflow = imageElement.naturalWidth + $scope.layer.x > container.clientWidth;
                    const heightOverflow = imageElement.naturalHeight + $scope.layer.y > container.clientHeight;
                    let expectedWidth, expectedHeight, expectedWidth2, expectedHeight2;

                    if (widthOverflow) {
                        expectedWidth = container.clientWidth - $scope.layer.x;
                        expectedHeight = expectedWidth / $scope.ratio;
                    } else {
                        expectedWidth = expectedWidth2 = imageElement.naturalWidth;
                    }
                    if (heightOverflow) {
                        expectedHeight2 = container.clientHeight - $scope.layer.y;
                        expectedWidth2 = expectedHeight2 * $scope.ratio;
                    } else {
                        expectedHeight = expectedHeight2 = imageElement.naturalHeight;
                    }
                    $scope.layer.w = Math.min(expectedWidth, expectedWidth2 || expectedWidth);
                    $scope.layer.h = Math.min(expectedHeight, expectedHeight2 || expectedHeight);
                }

                // Apply changes
                $scope.$safeApply();
            };

            /**
                * Edit Image
            */

            $scope.editImage = async function () {
                const id = $scope.layer.media.src.split('/workspace/document/')[1].split('?')[0];
                $scope.layer.media.src = $scope.layer.media.src.split("?")[0];
                
                try {
                    const response = await workspaceService.fetchDocuments({filter:"all", id});
                    const image = await response[0];

                    if (response.length == 0) {
                        notify.error('scrapbook.error.right');
                        console.warn("[imageEditor] could not found document for id: ", id);
                    } else {
                        $scope.displayImageEditor(image);
                    }
                    $scope.$safeApply();
                } catch (err) {
                    console.log('fetch failed', err);
                }
            }

            $scope.displayImageEditor = function (image) {
                $scope.display.editImage = true;
                $scope.display.layerImage = $scope.layer;
                $scope.display.editedImage = image;
            }
        }],
        controllerAs: '$ctrl',
        template: `
        <placed-block draggable resizable draggable-prevent-scroll class="media scrapbook-layer-image"
                    resize-thickness="[[display.resizeThickness]]" ratio="[[ratio]]" preserve-ratio="true"
                    x="layer.x" y="layer.y" w="layer.w" h="layer.h" z="layer.z">
            <i class="close" ng-click="removeLayer(layer)"></i>
            <div class="image-container">
                <img draggable="false" ng-src="[[layer.media.src]]" ng-load="onload($event)"/>
            </div>
            <div class="image-contextual-menu">
                <button class="edit-image" ng-click="editImage()"><i18n>scrapbook.edit.btn</i18n></button>
            </div>
            <div class="absolute"></div>
            <div class="resize"><i class="resize-full" style="pointer-events: none;"></i></div>
        </placed-block>
        `
    };
});
