import { Behaviours, ng, notify, idiom, template, model } from "entcore";
import {
  Folder,
  Root,
  Folders,
  Filters,
  ScrapBook,
  BaseFolder,
  scrapbook,
} from "../model";
import { ScrapBookModel } from "./commons";

export interface FolderControllerScope {
  root: Root;
  currentFolder: Folder | Root;
  create: {
    userFolder: Folder;
  };
  select: {
    all: boolean;
  };
  display: {
    isEditingInfos?: boolean;
    createFolder?: boolean;
    moveScrapbooks?: boolean;
    searchText?: string;
  };
  move: {
    targetFolder: Folder;
    newFolder: boolean;
  };
  filters: typeof Filters;
  scrapbook: ScrapBookModel;
  printScrapbook(scrapbook: ScrapBookModel): void;
  editCurrentScrapbook(): void;
  openElement(el: Folder | ScrapBook): void;
  domove(): void;
  selectionContains(folder: Folder): boolean;
  trashSelection(): void;
  isTrashFolder(): boolean;
  hasSelectedElements(): boolean;
  hasSelectedScrapbooks(): boolean;
  hasSelectedFolders(): boolean;
  hasOneElement(): boolean;
  hasOneFolder(): boolean;
  hasOneScrapbook(): boolean;
  openFolder(folder: Folder): void;
  searchScrapbook(blog: ScrapBook): void;
  searchFolder(folder: Folder): void;
  createUserFolder(): void;
  exportHtml(): void;
  openRoot(): void;
  openMyScrapbooks(): void;
  switchAll(): void;
  newScrapbook(): void;
  editInfos(): void;
  saveInfos(scrapbook: ScrapBookModel): void;
  closeInfos(): void;
  removeIcon(): void;
  openTrash(): void;
  removeSelection(): void;
  copyInMyScrapbooks(): void;
  moveScrapbooks(dest: Folder): void;
  openView(name: string, container: string): void;
  dropTo(folder: Folder | string, event: any): void;
  dropToTrash(event: any): void;
  share(): void;
  openScrapbook(scrapbook: ScrapBook): void;
  restore(): void;
  getCoverColor(): string;
  isTrashFolder(): boolean;
  showToasterOnPropertiesView(): boolean;
  hasFiltersActive(): boolean;
  displayLibraryIncentive(): boolean;
  showScrapbookLoader(): boolean;
  showEmptyScreenForScrapbookEditor(): boolean;
  showEmptyScreenForScrapbookViewer(): boolean;
  showEmptyScreenForCreate(): boolean;
  showEmptyScreenForView(): boolean;
  showEmptyScreenForFilters(): boolean;
  showEmptyScreenForTrash(): boolean;
  //
  safeApply: any;
  $parent: any;
  empty: boolean;
}
export function FolderDelegate($scope: FolderControllerScope, $rootScope) {
  $scope.safeApply = function (fn?) {
    const phase = this.$root && this.$root.$$phase;
    if (phase == "$apply" || phase == "$digest") {
      if (fn && typeof fn === "function") {
        fn();
      }
    } else {
      this.$apply(fn);
    }
  };
  //INIT
  $scope.currentFolder = Folders.root;
  $scope.currentFolder.sync();
  $scope.root = Folders.root;
  $scope.filters = Filters;
  $scope.filters.mine = true;
  $scope.create = {
    userFolder: new Folder(),
  };
  $scope.move = {
    targetFolder: undefined,
    newFolder: false,
  };
  $rootScope.$on("share-updated", async () => {
    for (let scrap of $scope.currentFolder.selection) {
      await (scrap as ScrapBook).sync();
    }
    $scope.safeApply();
  });
  $scope.openView("library/icons-list", "list");
  $scope.select = { all: false };
  BaseFolder.eventer.on("refresh", () => $scope.safeApply());
  ScrapBook.eventer.on("save", () => $scope.safeApply());
  //=== Private methods
  const resetSelection = () => {
    $scope.currentFolder.deselectAll();
  };
  //=== Public methods
  $scope.isTrashFolder = () => {
    return $scope.currentFolder._id == "trash";
  };
  $scope.hasOneElement = () => $scope.currentFolder.selection.length == 1;
  $scope.hasOneScrapbook = () =>
    $scope.hasOneElement() && $scope.currentFolder.selectionIsRessources;
  $scope.hasOneFolder = () =>
    $scope.hasOneElement() && $scope.currentFolder.selectionIsFolders;
  $scope.openElement = (el: Folder | ScrapBook) => {
    resetSelection();
    if (el instanceof Folder) {
      $scope.openFolder(el as Folder);
    } else {
      $scope.openScrapbook(el as ScrapBook);
    }
  };
  $scope.isTrashFolder = () => {
    return $scope.currentFolder._id == "trash";
  };
  $scope.hasSelectedElements = () => {
    return $scope.currentFolder.selectedLength > 0;
  };
  $scope.hasSelectedScrapbooks = () => {
    return (
      $scope.currentFolder.selection.filter((e) => e instanceof ScrapBook)
        .length > 0
    );
  };
  $scope.hasSelectedFolders = () => {
    return (
      $scope.currentFolder.selection.filter((e) => e instanceof Folder).length >
      0
    );
  };
  $scope.openFolder = (folder) => {
    resetSelection();
    $scope.currentFolder.children.deselectAll();
    $scope.currentFolder = folder;
    $scope.currentFolder.sync();
  };
  $scope.printScrapbook = (scrapbook) => {
    if (scrapbook) {
      window.open(
        `/scrapbook/print#/print-scrapbook/${scrapbook._id}`,
        "_blank"
      );
    }
  };

  $scope.selectionContains = (folder: Folder) => {
    let contains = false;
    let selection: (ScrapBook | Folder)[] = $scope.currentFolder.selection;
    selection.forEach((item) => {
      if (item instanceof Folder) {
        contains = contains || item.contains(folder) || item._id === folder._id;
      }
    });

    return contains;
  };

  $scope.domove = async () => {
    let folder = $scope.currentFolder as Folder;
    await folder.moveSelectionTo($scope.move.targetFolder);
    await Folders.root.sync();
    await $scope.currentFolder.sync();
    await $scope.move.targetFolder.sync();
    $scope.safeApply();
  };

  $scope.searchScrapbook = (item: ScrapBook) => {
    return (
      !$scope.display.searchText ||
      idiom
        .removeAccents(item.title.toLowerCase())
        .indexOf(
          idiom.removeAccents($scope.display.searchText).toLowerCase()
        ) !== -1
    );
  };

  $scope.searchFolder = (item: Folder) => {
    return (
      !$scope.display.searchText ||
      idiom
        .removeAccents(item.title.toLowerCase())
        .indexOf(
          idiom.removeAccents($scope.display.searchText).toLowerCase()
        ) !== -1
    );
  };

  $scope.trashSelection = async () => {
    await $scope.currentFolder.trashSelection();
    $scope.safeApply();
    notify.info("scrapbook.selection.trashed");
  };

  $scope.createUserFolder = async () => {
    $scope.create.userFolder.parentId = $scope.currentFolder._id;
    await $scope.create.userFolder.save();
    $scope.currentFolder.children.push($scope.create.userFolder);
    $scope.display.createFolder = false;
    $scope.create.userFolder = new Folder();
    $scope.safeApply();
  };

  $scope.exportHtml = () => {
    const scrapbook = $scope.currentFolder.selection[0] as ScrapBook;
    scrapbook.exportHtml();
  };

  $scope.switchAll = function () {
    if ($scope.select.all) {
      $scope.currentFolder.ressources.selectAll();
    } else {
      $scope.currentFolder.ressources.deselectAll();
    }
  };

  $scope.newScrapbook = function () {
    window.location.hash = "/create-scrapbook/";
  };

  $scope.saveInfos = async function (oldScrap) {
    const json = oldScrap.toJSON();
    const original = Folders.root.findRessource(json._id) || new ScrapBook();
    const _scrapbook = original.fromOldModel(json);

    if (!_scrapbook.title) {
      notify.error("scrapbook.title.missing");
      return;
    }

    await _scrapbook.save();

    setTimeout(() => {
      window.open("/scrapbook?view=home", "_self");
    }, 1000);
  };

  $scope.closeInfos = function () {
    $scope.scrapbook = undefined;
    $scope.openView("library/library", "main");
    $scope.openView("library/icons-list", "list");
    window.location.hash = "";
    $scope.safeApply();
  };

  $scope.editInfos = async function () {
    const scrapbook = $scope.currentFolder.selection[0];
    window.location.hash = "/edit-scrapbook/" + scrapbook._id;
  };

  $scope.removeIcon = function () {
    $scope.scrapbook.removeIcon();
  };

  $scope.openRoot = function () {
    resetSelection();
    $scope.openFolder(Folders.root as Folder);
    $scope.safeApply();
  };

  $scope.openMyScrapbooks = function () {
    resetSelection();
    $scope.currentFolder = Folders.root;
    $scope.openView("library/icons-list", "list");
  };

  $scope.openTrash = async function () {
    resetSelection();
    $scope.currentFolder = Folders.trash;
    await $scope.currentFolder.sync();
    $scope.openView("library/icons-list", "list");
  };

  $scope.removeSelection = async function () {
    await $scope.currentFolder.removeSelection();
    $scope.safeApply();
  };

  $scope.copyInMyScrapbooks = function () {
    notify.info("duplicate.start");
    const scraps = $scope.currentFolder.ressources.sel.selected;
    if ($scope.currentFolder instanceof Root) {
      ScrapBook.copyToRoot(scraps);
    } else {
      ScrapBook.copyToFolder(scraps, $scope.currentFolder);
    }
  };

  $scope.moveScrapbooks = async function (destination) {
    let folder = $scope.currentFolder as Folder;
    await folder.moveSelectionTo(destination);
    $scope.display.moveScrapbooks = false;
  };

  $scope.dropTo = async function (targetItem, $originalEvent) {
    let dataField =
      $originalEvent.dataTransfer.types.indexOf &&
      $originalEvent.dataTransfer.types.indexOf("application/json") > -1
        ? "application/json" //Chrome & Safari
        : $originalEvent.dataTransfer.types.contains &&
          $originalEvent.dataTransfer.types.contains("Text")
        ? "Text" //IE
        : undefined;
    let originalItem: string = JSON.parse(
      $originalEvent.dataTransfer.getData(dataField)
    );

    if (targetItem instanceof Folder && originalItem === targetItem._id) {
      return;
    }
    let scrapbooks = await Folders.ressources();
    let actualItem: ScrapBook | Folder = scrapbooks.find(
      (w) => w._id === originalItem
    );
    if (!actualItem) {
      let folders = await Folders.folders();
      actualItem = folders.find((f) => f._id === originalItem);
    }
    await actualItem.moveTo(targetItem);
    await $scope.currentFolder.sync();
    $scope.safeApply();
    if (targetItem instanceof Folder) {
      targetItem.save();
    }
  };

  $scope.dropToTrash = function ($originalEvent) {
    const newScrapbook = new ScrapBook(
      JSON.parse($originalEvent.dataTransfer.getData("Text"))
    );
    newScrapbook.toTrash();
  };

  $scope.share = function () {
    $rootScope.shared = $scope.currentFolder.ressources.sel.selected;
    $scope.openView("share", "lightbox");
  };

  $scope.openScrapbook = function (scrapbook) {
    window.location.hash = "/view-scrapbook/" + scrapbook._id;
  };

  $scope.restore = async () => {
    await $scope.currentFolder.restoreSelection();
    $scope.safeApply();
  };

  $scope.getCoverColor = function () {
    return $scope.scrapbook.coverColor ? $scope.scrapbook.coverColor : "";
  };

  $scope.showToasterOnPropertiesView = function () {
    return (
      !$scope.hasSelectedElements() ||
      template.contains("list", "scrapbook-infos")
    );
  };

  $scope.hasFiltersActive = () => {
    return $scope.filters.mine && $scope.filters.shared;
  };

  $scope.empty = true;
  Folders.onChange.subscribe((isEmpty: boolean) => {
    $scope.empty = isEmpty;
  });

  $scope.displayLibraryIncentive = function (): boolean {
    return (
      model.me.hasWorkflow(
        Behaviours.applicationsBehaviours.scrapbook.rights.workflow.publish
      ) && $scope.root.myResourcesLength >= 5
    );
  };

  $scope.showScrapbookLoader = () => {
    return !$scope.root.folderSync || !$scope.root.resourceSync;
  };

  $scope.showEmptyScreenForScrapbookEditor = () => {
    if ($scope.showScrapbookLoader()) return false;
    return !$scope.display.isEditingInfos && $scope.empty;
  };

  $scope.showEmptyScreenForScrapbookViewer = () => {
    if ($scope.showScrapbookLoader()) return false;
    return !$scope.display.isEditingInfos && $scope.empty;
  };

  $scope.showEmptyScreenForCreate = () => {
    if ($scope.showScrapbookLoader()) return false;
    return (
      !$scope.display.isEditingInfos &&
      !$scope.empty &&
      !$scope.isTrashFolder() &&
      $scope.hasFiltersActive() &&
      !$scope.currentFolder.ressources.all.length &&
      !$scope.currentFolder.children.all.length
    );
  };

  $scope.showEmptyScreenForView = () => {
    if ($scope.showScrapbookLoader()) return false;
    return (
      !$scope.display.isEditingInfos &&
      !$scope.empty &&
      !$scope.isTrashFolder() &&
      $scope.hasFiltersActive() &&
      !$scope.currentFolder.ressources.all.length &&
      !$scope.currentFolder.children.all.length
    );
  };

  $scope.showEmptyScreenForFilters = () => {
    if ($scope.showScrapbookLoader()) return false;
    return (
      !$scope.display.isEditingInfos &&
      !$scope.empty &&
      !$scope.hasFiltersActive() &&
      !$scope.currentFolder.ressources.filtered.length &&
      !$scope.currentFolder.children.all.length
    );
  };

  $scope.showEmptyScreenForTrash = () => {
    if ($scope.showScrapbookLoader()) return false;
    return (
      !$scope.display.isEditingInfos &&
      !$scope.empty &&
      $scope.isTrashFolder() &&
      !$scope.currentFolder.ressources.all.length &&
      !$scope.currentFolder.children.all.length
    );
  };
}
