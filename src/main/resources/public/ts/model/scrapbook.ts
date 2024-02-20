import { Selectable, Model, Selection, Eventer, Mix } from "entcore-toolkit";
import http from "axios";
import { Shareable, Rights, notify, moment, model, idiom } from "entcore";
import { Folders, Folder, Filters } from "./folder";
type ScrapBookData = {
  _id: string;
  owner: { userId: string; displayName: string };
  trashed: number;
  folder?: number;
  title: string;
  thumbnail: string;
  icon: string;
};
export class ScrapBook
  extends Model<ScrapBook>
  implements Selectable, Shareable
{
  static eventer = new Eventer();
  _id: string;
  selected: boolean;
  thumbnail: string;
  description: string;
  rights: Rights<ScrapBook> = new Rights(this);
  ownerId: string;
  owner: { userId: string; displayName: string };
  shared: any;
  trashed: number = 0;
  title: string;
  subTitle: string;
  pages: any;
  shortenedTitle: string;
  icon: string;
  coverColor: string;
  folder?: number;
  modified: {
    $date: number;
  };
  created: {
    $date: number;
  };
  pageOrder: string[];
  get lastModified(): string {
    return moment(this.modified.$date).format("DD/MM/YYYY");
  }
  get hasNotIcon() {
    return !this.hasIcon;
  }
  get hasIcon() {
    return this.icon !== undefined && this.icon.trim().length > 0;
  }
  get icon120() {
    return `${this.icon}?thumbnail=120x120`;
  }
  constructor(data?: ScrapBookData) {
    super({
      create: "/scrapbook",
      update: "/scrapbook/:_id",
      sync: "/scrapbook/get/:_id",
    });
    this.fromJSON(data);
  }
  fromOldModel(arg: {
    _id: string;
    title: string;
    subTitle: string;
    coverColor: string;
    icon: string;
    pages: any[];
  }): ScrapBook {
    const { _id, coverColor, icon, pages, subTitle, title } = arg;
    this._id = _id;
    this.coverColor = coverColor;
    this.icon = icon;
    this.pages = pages;
    this.subTitle = subTitle;
    this.title = title;
    return this;
  }
  async fromJSON(data: ScrapBookData) {
    if (data) {
      for (let i in data) {
        this[i] = data[i];
      }
      this._id = data._id;
      this.owner = data.owner as any;
      if (typeof data.trashed == "boolean") {
        this.trashed = data.trashed ? 1 : 0;
      }
      this.shortenedTitle = data.title || "";
      if (this.shortenedTitle.length > 40) {
        this.shortenedTitle = this.shortenedTitle.substr(0, 38) + "...";
      }
      this.icon = data.icon || "";
    }
    this.rights.fromBehaviours();
  }
  get myRights() {
    return this.rights.myRights;
  }
  async load(cb) {
    if (this._id) {
      await this.sync();
      const pages = await this.getPages();
      this.pages = pages || [];
      this.pages.forEach((p, i) => (p.index = i + 1)); // Index 0 is scrapbook's cover
      if (typeof cb === "function") {
        cb();
      }
    }
  }
  async getPages() {
    return this.http
      .get(`/scrapbook/${this._id}/pages`)
      .then((response) => response.data);
  }

  async save() {
    if (this._id) {
      const { title, subTitle, coverColor, icon, pages, trashed } = this;
      await this.update({ title, subTitle, coverColor, icon, trashed } as any);
    } else {
      const { title, subTitle, coverColor, icon } = this;

      const searchParams = new URLSearchParams(window.location.search);
      const folder = searchParams.get("folderid");
      const hasSearchParams = searchParams.has("folderid");
      const isNotRootFolder = hasSearchParams && folder !== "default";

      const res = await this.create({
        title,
        subTitle,
        coverColor,
        icon,
        ...(isNotRootFolder && { folder: parseInt(folder) }),
      } as any);

      //refresh
      this._id = res.data._id;
      this.owner = {
        userId: model.me.userId,
        displayName: model.me.username,
      };
      this.modified = {
        $date: new Date().getTime(),
      };
      this.rights.fromBehaviours();
      //update root
      Folders.provideRessource(this);
      Folders.root.ressources.all.push(this);
      Folders.root.ressources.refreshFilters();
      Folder.eventer.trigger("refresh");

      Folders.onChange.next(
        !(
          (await Folders.ressources()).length ||
          (await Folders.folders()).length
        )
      ); // ICI
    }
    ScrapBook.eventer.trigger("save");
  }
  removeIcon() {
    this.icon = undefined;
    Folder.eventer.trigger("change");
  }
  async remove() {
    Folders.unprovide(this);
    await http.delete("/scrapbook/" + this._id);
    Folders.onChange.next(
      !((await Folders.ressources()).length || (await Folders.folders()).length)
    ); // ICI
  }
  async restore() {
    if (this.owner.userId == model.me.userId || this.myRights.manager) {
      this.trashed = 0;
      await this.save();
      const shouldUnlink = await this.isParentTrashed();
      if (shouldUnlink) {
        await this.unlinkParent();
      }
    }
  }
  async toTrash() {
    if (this.owner.userId == model.me.userId || this.myRights.manager) {
      this.trashed = 1;
      await this.save();
      Folders.trash.sync();
    } else {
      //shared ressources are moved to root
      await this.unlinkParent();
    }
  }
  async unlinkParent() {
    const origins = await Folders.findFoldersContaining(this);
    const promises = origins.map(async (origin) => {
      origin.detachRessource(this._id);
      await origin.save();
    });
    await Promise.all(promises);
  }
  async isParentTrashed() {
    const origins = await Folders.findFoldersContaining(this);
    for (let or of origins) {
      if (or.trashed) {
        return true;
      }
    }
    return false;
  }
  async moveTo(target: Folder | string) {
    const origins = await Folders.findFoldersContaining(this);
    const promises = origins.map(async (origin) => {
      origin.detachRessource(this._id);
      await origin.save();
    });
    await Promise.all(promises);
    if (target instanceof Folder && target._id) {
      target.attachRessource(this._id);
      await target.save();
      await Folders.root.sync();
    } else {
      await Folders.root.sync();
      if (target === "trash") {
        await this.toTrash();
      }
    }
  }
  copy(): ScrapBook {
    let data = JSON.parse(JSON.stringify(this));
    data.published = undefined;
    data.title = "Copie_" + data.title;
    return Mix.castAs(ScrapBook, data);
  }

  exportHtml(): void {
    window.open(`/scrapbook/exportHtml/${this._id}`);
  }

  toJSON() {
    const { trashed } = this;
    return {
      trashed,
      _id: this._id,
      title: this.title,
      pages: this.pages,
    };
  }
  private static copyScrapbooks(scrapbooks: ScrapBook[], folder?: Folder) {
    return async (callback?: () => void) => {
      try {
        for (let item of scrapbooks) {
          const dataReply = await http.post("/archive/duplicate", {
            application: "scrapbook",
            resourceId: item._id,
          });
          const reply = dataReply.data;
          const id: string = reply.duplicateId;
          if (folder) {
            folder.ressourceIds.push(id);
          } else {
            Folders.root.ressourceIds.push(id);
          }
          const fetched = new ScrapBook({ _id: id } as any);
          await fetched.sync();
          Folders.provideRessource(fetched);
          Folders.root.ressources.all.push(fetched);
        }
        if (folder) {
          await folder.save();
          await folder.sync();
        } else await Folders.root.sync();
        callback && callback();
        notify.info("duplicate.done");
      } catch (e) {
        notify.error("duplicate.error");
      }
    };
  }
  static copyToRoot(scrapbooks: ScrapBook[], callback?: () => void) {
    ScrapBook.copyScrapbooks(scrapbooks)(callback);
  }
  static copyToFolder(
    scrapbooks: ScrapBook[],
    folder: Folder,
    callback?: () => void
  ) {
    ScrapBook.copyScrapbooks(scrapbooks, folder)(callback);
  }
}

export class ScrapBooks {
  filtered: ScrapBook[];
  sel: Selection<ScrapBook>;

  get all(): ScrapBook[] {
    return this.sel.all;
  }

  set all(list: ScrapBook[]) {
    this.sel.all = list;
  }

  constructor() {
    this.sel = new Selection([]);
  }

  async fill(ids: string[]): Promise<void> {
    let scrapBooks = await Folders.ressources();
    this.all = scrapBooks.filter(
      (w) => ids.indexOf(w._id) !== -1 && !w.trashed
    );
    this.refreshFilters();
  }

  async duplicateSelection(): Promise<void> {
    for (let scrapBook of this.sel.selected) {
      let copy = scrapBook.copy();
      await copy.save();
      await copy.rights.fromBehaviours();
      this.all.push(copy);
      Folders.provideRessource(copy);
    }
    this.refreshFilters();
  }

  removeSelection() {
    this.sel.selected.forEach(function (scrapBook) {
      scrapBook.remove();
    });
    this.sel.removeSelection();
    notify.info("scrapbook.removed");
  }

  async toTrash(): Promise<any> {
    for (let scrapBook of this.all) {
      await scrapBook.toTrash();
    }
  }

  removeScrapBook(scrapBook: ScrapBook) {
    let index = this.all.indexOf(scrapBook);
    this.all.splice(index, 1);
  }

  refreshFilters() {
    this.filtered = this.all
      .filter((w) => {
        return (
          (Filters.shared && w.owner.userId != model.me.userId) ||
          (Filters.mine && w.owner.userId == model.me.userId)
        );
      })
      .sort((a, b) => {
        try {
          return (a.modified.$date - b.modified.$date) * -1;
        } catch (e) {
          return 0;
        }
      });
  }

  selectAll() {
    this.sel.selectAll();
  }
  deselectAll() {
    this.sel.deselectAll();
  }
}
