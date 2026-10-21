import { _, Rights, httpPromisy, trackingService } from 'entcore';
import * as rx from "rxjs";
import { http, notify, model as baseModel, Collection, idiom, BaseModel } from 'entcore';
import { LayerModel, PageModel, ScrapBookModel } from '../controllers/commons';
import { TAB_ID } from '../commons/tabId';

interface ScrapbookModelModel extends BaseModel{
	myScrapbooks: any;
	sharedScrapbooks: any;
	trash: any;
	build: any;
}

const model = baseModel as ScrapbookModelModel;
const drawzoneW = 790, drawzoneH = 575;
const onScrapbookChanges = new rx.Subject();
const keepAliveDelay = 2000;
function createPropertyFromExample<T>(example:T, updateProperty="lastUpdate"):T{
	const object:any = {};
	for(const name in example){
		Object.defineProperty(object,name, {
			get: function(){
				return object["_" + name];
			},
			set: function(value){
				onScrapbookChanges.next(this);
				object[updateProperty] = new Date();
				return object["_" + name] =  value;
			}
		})
		object[name] = example[name];
	}
	return object;
}
function createProperty(object: any, name:string, updateProperty="lastUpdate"){
	Object.defineProperty(object,name, {
		get: function(){
			return object["_" + name];
		},
		set: function(value){
			onScrapbookChanges.next(this);
			object[updateProperty] = new Date();
			return object["_" + name] =  value;
		}
	})
	return object;
}

function createProperties(object: any, names:string[], updateProperty="lastUpdate"){
	names.forEach(name=>createProperty(object,name,updateProperty));
	return object;
}

function createPropertiesFromExample<T>(object: any, names:string[], example:T, updateProperty="lastUpdate"){
	names.forEach(name=>{
		createProperty(object,name,updateProperty);
		if(example) object[name] = example[name];
	});
	return object;
}

export const scrapbook = {
	Layer: function(type){
		const self :LayerModel = this;
		createProperties(self,["x","y","z","w","h","media"]);
		if(typeof type === 'string'){
			self.media = createPropertyFromExample({
				type: type
			});
			if(type === 'text'){
				self.h = 200;
				self.w = 330;
			}
		}
		else if(typeof type === 'object'){
			if(!type.z){
				type.z = 0;
			}
			this.updateData(type);
		}
		self.hasChanged = function(since:Date){
			if(self.lastUpdate > since) return true;
			else if(self.media && self.media.lastUpdate > since) return true;
			return false;
		}
	},
	Page: function(data?){
		const self :PageModel = this;
		createPropertiesFromExample(self,["background", "backgroundColor", "index", "layers", "version"], data);
		this.collection(scrapbook.Layer, {
			moveToTop: function(layer){
				layer.z = this.nextLayerIndex();
			},
			nextLayerIndex: function(){
				var layerIndex = 0;
				this.all.forEach(function(item){
					if(item.z > layerIndex){
						layerIndex = item.z + 1;
					}
				});
				return layerIndex;
			},
			addLayer: function(layer){
				layer.id = this.length();
				this.push(layer);
				this.moveToTop(layer);
				this.autoPlaceLayer(layer);
				this.lastUpdate = new Date();
				onScrapbookChanges.next(this);
			},
			autoPlaceLayer: function(layer){
				const isThereALayerHere = function(x: number, y: number) {
					const found = this.all.find(el => {
						const threshold = 24;
						return el.x > x - threshold && el.x < x + threshold 
							&& el.y > y - threshold && el.y < y + threshold 
					});
					if (!found || found === layer) return false;
					return true;
				}.bind(this);
				let x = 0, y = 0;
				while (isThereALayerHere(x, y)) {
					x += 24;
					y += 24;
				}
				layer.x = x;
				layer.y = y;
				layer.w = layer.x + layer.w > drawzoneW ? drawzoneW - layer.x : layer.w;
				layer.h = layer.y + layer.h > drawzoneH ? drawzoneH - layer.y : layer.h;
			},
			
		});

		if(data && data.layers){
			this.layers.load(data.layers);
		}

		self.hasChanged = function(since:Date){
			if(self.lastUpdate > since) return true;
			for(const layer of self.layers.all){
				if(layer.hasChanged(since)) return true;
			}
			return false;
		}
	},
	Scrapbook: function(data?){
		const self :ScrapBookModel = this;
		createPropertiesFromExample(self,["title","subTitle","coverColor","icon","pages"], data)
		self.rights = new Rights(self)
		Object.defineProperty(self, "myRights",{
			get : function(){
				return self.rights.myRights;
			},set:function(m){
				self.rights.myRights = m;
			}
		})
		this.collection(scrapbook.Page, {});
		if(data){
			if(!self.pageIndex){
				self.pageIndex = 0;
			}

			if(data._id){

			}
			if(data.pages){
				this.pages.load(data.pages);
			}
		}

		this.behaviours("scrapbook");
		self.hasChanged = function(since:Date){
			if(self.lastUpdate > since) return true;
			for(const page of self.pages.all){
				if(page.hasChanged(since)) return true;
			}
			return false;
		}
		self.guardObjectReset = function(){
			self.lastUpdate = new Date();
			self.lastReset = new Date();
		}
		self.guardObjectIsDirty = function() {
			return self.hasChanged(self.lastReset);
		}
		self.guardOnUserConfirmNavigate = function(canNavigate){
			if(canNavigate) {
			    http().post(`/scrapbook/${self._id}/release-locks?tabid=${TAB_ID}`, {});
			    if(self.hasChanged(self.lastReset)){
				    self.trackingEvent.onCancel();
			    }
			}
		}
        self.onLayerRemoved = function() {
            self.lastUpdate = new Date();
        }
		self.lastReset = new Date();//set reset date
		self.trackingEvent =trackingService.trackEdition({resourceId:self._id, resourceUri:`/scrapbook/${self._id || 'new'}`}); 
		self.trackingEvent.disabled = true;//enable only in edit mode
		//listen changes
		onScrapbookChanges.subscribe(()=>{
			if(self.hasChanged(self.lastReset)){
				self.trackingEvent.onStart(true);
			}
		})
	},
	Folder: function(api){
		this.updateData(api);

		this.collection(scrapbook.Scrapbook, {
			behaviours: 'scrapbook',
			sync: api.get,
			remove: function(){
				this.selection().forEach(function(scrapbook){
					if(api.name === 'trash'){
						http().delete('/scrapbook/' + scrapbook._id);
					}
					else{
						http().put('/scrapbook/' + scrapbook._id + '/trash');
					}
				});
				this.removeSelection();
			}
		});
	},
	UserFolder: function(){}
}

scrapbook.Page.prototype.toJSON = function(){
	return {
		background: this.background,
		backgroundColor: this.backgroundColor,
		index: this.index,
		version: this.version,
		layers: _.map(this.layers.all, function(layer){
            const media = layer.media ? { type: layer.media.type, src: layer.media.src } : null;
			return {
				x: layer.x,
				y: layer.y,
				w: layer.w,
				h: layer.h,
				z: layer.z,
				media: media
			}
		})
	}
};

scrapbook.Scrapbook.prototype.get = function(cb){
    http().get('/scrapbook/get/' + this._id).done(function(content){
        if(!this.pageIndex){
			this.pageIndex = 0;
		}

        this.updateData({
			coverColor: content.coverColor,
            icon: content.icon,
            subTitle: content.subTitle,
            title: content.title,
            modified: content.modified || this.modified,
            owner: content.owner || this.owner,
            _id: content._id || this._id
        });

        http().get(`/scrapbook/${this._id}/pages`).done(pages => {
            content.pages = _.map(pages, function(page, index){
                if(!page.index){
                    page.index = index + 1;
                }
                return page;
            });

            if(content.pages){
                this.pages.load(content.pages);
            }

            if(typeof cb === 'function'){
                cb()
            }
        });
    }.bind(this))
}

scrapbook.Scrapbook.prototype.getPage = function(pageIndex){
	return this.pages.findWhere({ index: pageIndex }) || this.pages.all[pageIndex];
};

scrapbook.Scrapbook.prototype.newPage = function(newPage, atIndex: number) {
	if(!newPage){
		newPage = new scrapbook.Page();
	}
	newPage.index = !!atIndex ? atIndex : this.pageIndex + 1;
     return new Promise((resolve, reject) => {
        this.http.post(`/scrapbook/${this._id}/pages`, newPage)
        .then(response => {
            this.pages.forEach(function(page){
                if(page.index >= newPage.index){
                    page.index ++;
                }
            });
            this.pages.splice(newPage.index - 1, 0, newPage);
            const createdPage = response.data;
            newPage.version = createdPage.version;
            newPage.id = createdPage.id;
            this.startPageModification(newPage.index)
            .then(() => resolve(newPage))
            .catch(reject);
        })
        .catch(reject);
    });
};

scrapbook.Scrapbook.prototype.duplicatePage = function(index){
	var newPage = new scrapbook.Page();
	this.getPage(index).layers.forEach(function(layer){
		newPage.layers.push(new scrapbook.Layer({
			x: layer.x,
			y: layer.y,
			w: layer.w,
			h: layer.h,
			media:{
				type: layer.media.type,
				src: layer.media.src
			}
		}))
	});
	newPage.background = this.getPage(index).background ? this.getPage(index).background : undefined;
	newPage.backgroundColor = this.getPage(index).backgroundColor ? this.getPage(index).backgroundColor : undefined;
	return this.newPage(newPage, index + 1);

};

scrapbook.Scrapbook.prototype.removePage = function(pageIndex){
    return new Promise<void>((resolve, reject) => {
        const pageToDelete = this.getPage(pageIndex);
        if(pageToDelete) {
            this.http.delete(`/scrapbook/${this._id}/pages/${pageToDelete.id}`)
            .then(response => {
                this.pages.removeAt(pageIndex - 1);
                this.pages.all.forEach(function(page){
                    if(page.index > pageIndex){
                        page.index --;
                    }
                });
                resolve();
            })
            .catch(err => reject(err));
        } else {
            resolve();
        }
    });
};

scrapbook.Scrapbook.prototype.toJSON = function(){
	return {
		_id:this._id,
		title: this.title,
		subTitle: this.subTitle,
		coverColor: this.coverColor,
		icon: this.icon,
		pages: this.pages.all
	};
}
scrapbook.Scrapbook.prototype.save = function(cb, errorCb){
	var content = {
		title: this.title,
		subTitle: this.subTitle,
		coverColor: this.coverColor,
		icon: this.icon,
		pages: this.pages.all
	};
	const promise = httpPromisy().putJson('/scrapbook/' + this._id, content).then(function(){
		if(typeof cb === 'function'){
			cb();
		}
	}, function() {
		if(typeof errorCb === 'function'){
			errorCb();
		}
	});
	return promise;
};

scrapbook.Scrapbook.prototype.trash = function(){
	http().put('/scrapbook/' + this._id + '/trash').done(function(){
		model.myScrapbooks.scrapbooks.sync();
		model.trash.scrapbooks.sync();
	});
};

scrapbook.Scrapbook.prototype.create = function(cb){
	var content = {
		title: this.title,
		subTitle: this.subTitle,
		icon: this.icon,
		coverColor: this.coverColor
	};

	http().postJson('/scrapbook', content).done(function(){
		model.myScrapbooks.sync();
		model.myScrapbooks.one('scrapbooks.sync', function(){
			if(typeof cb === 'function'){
				cb();
			}
		});
	}.bind(this));
};

/**
* @param {pageIndex} Index (1-based) of the page whose lock we want to keep
* @param {onKeepAliveInterrupted} Callback which will be called when the lock cannot be kept anymore with the error code
* as the 1st parameter and a boolean indicating if the page should be reloaded as the 2nd parameter
**/
scrapbook.Scrapbook.prototype.startKeepAlive = function(pageIndex, onKeepAliveInterrupted: ((errorMsg:string, reload:boolean) => any)) {
    this.stopKeepAlive();
    const page = this.getPage(pageIndex);
    let promiseModification;
    if(page) {
        const pageId = page.id;
        this._keepAliveHandle = pageId;
        setTimeout(() => this._doKeepAlive(pageId, onKeepAliveInterrupted), keepAliveDelay);
    } else {
        // TODO JBE what should I do here ?
        promiseModification = Promise.reject("not.implemented"); // TODO JBE
    }
}

scrapbook.Scrapbook.prototype.stopKeepAlive = function(pageIndex) {
    if(this._keepAliveHandle) {
        this._keepAliveHandle = null;
    }
}

scrapbook.Scrapbook.prototype._doKeepAlive = function(pageId, onKeepAliveInterrupted: ((errorMsg:string, reload:boolean) => any)) {
    if(this._keepAliveHandle === pageId) {
        let keepAlivePromise: Promise<any>;
        // If the scrapbook has changed since the last time we made a keep alive call (-300 ms just to be sure)
        // we perform the call
        if(this.hasChanged(new Date(Date.now() - keepAliveDelay - 300))) {
            keepAlivePromise = this.http.post(`/scrapbook/${this._id}/pages/${pageId}/keep-alive?tabid=${TAB_ID}`, {});
        } else {
            keepAlivePromise = Promise.resolve();
        }
        keepAlivePromise.then(() => setTimeout(() => this._doKeepAlive(pageId, onKeepAliveInterrupted), keepAliveDelay))
        .catch(error =>  {
            const response = error.response || {};
            const status = response.status;
            const data = response.data || {};
            const errorMsg = data.error || data.message || '';
            if (errorMsg === 'scrapbook.deleted' || errorMsg === 'scrapbook.page.not.found') {
                console.warn("Stopping keep alive because page has disappeared", errorMsg);
                onKeepAliveInterrupted && onKeepAliveInterrupted(errorMsg, false)
            } else if(errorMsg === 'not.locked' || errorMsg === 'lock.gone' || errorMsg==="lock.not.owned.bytab") {
                console.warn("Stopping keep alive because the lock is not ours ", errorMsg);
                // Update page and get out of edit mode
                onKeepAliveInterrupted && onKeepAliveInterrupted(errorMsg, true)
            } else {
                setTimeout(() => this._doKeepAlive(pageId, onKeepAliveInterrupted), keepAliveDelay)
            }
        });
    }
}
/**
* @param {pageIndex} Index (1-based) of the page to modify
* @param {onLockLost} Function to call when the lock could not be kept alive. It takes as a first parameter a boolean
* indicating if the page should be reloaded or not
**/
scrapbook.Scrapbook.prototype.startPageModification = function(pageIndex: number, onLockLost: (reloadPage:boolean) => void, force=false) {
    const myPage = this.getPage(pageIndex);
    let promiseModification;
    if(myPage) {
        const pageId = myPage.id;
        const pageVersion: number = typeof(myPage.version) === 'number' ? myPage.version : 0;
        promiseModification = new Promise<void>((resolve, reject) => {
            this.http.post(`/scrapbook/${this._id}/pages/${pageId}/start-modification?tabid=${TAB_ID}&force=${force}`, pageVersion)
            .then(response => {
                const pageFromServer = new scrapbook.Page({
                    ...response.data.page,
                    index: myPage.index
                });
                let indexOfPage = _.findIndex(this.pages.all, {'id': pageId});
                this.pages[indexOfPage] = pageFromServer;
                this.pages.all[indexOfPage] = pageFromServer;
                this.startKeepAlive(pageIndex, (errorMsg, shouldReload) => onLockLost && onLockLost(shouldReload));
                this.guardObjectReset();
                resolve();
            })
            .catch(error =>  this.handlePageUpsertResponse(error, resolve, reject, onLockLost));
        });
    } else {
        promiseModification = Promise.reject("scrapbook.page.does.not.exist"); // TODO JBE
    }
    return promiseModification;
};

scrapbook.Scrapbook.prototype.handlePageUpsertResponse = function(error, resolve, reject, onLockLost: (reloadPage:boolean) => void = null) {
    const response = error ? error.response || error : {};
    const status = response.status;
    const data = response.data || response;
    const errorMsg = data.error || data.message || '';
    if(errorMsg == 'page.wrong.version'){
        const updatedPage = {...data.page, index: this.pageIndex};
        const page = new scrapbook.Page(updatedPage);
        let indexOfPage = _.findIndex(this.pages.all, {'id': page.id});
        this.pages[indexOfPage] = page;
        this.pages.all[indexOfPage] = page;
        this.guardObjectReset();
        this.startPageModification(this.pageIndex, onLockLost).then(resolve).catch(reject);
    } else if(errorMsg === 'already.locked'){
         reject({
            key: 'scrapbook.page.already.locked',
            parameters: [data.page.lock.ownerName]
         });
    } else if(errorMsg === 'scrapbook.page.not.found' || status === 404) {
        this.pageIndex--;
        this.pages.removeAt(this.pageIndex);
        this.pages.all.splice(this.pageIndex, 1);
        reject('scrapbook.page.not.found');
    } else if(errorMsg){
        reject(errorMsg);
    } else if(status === 401) {
        reject('scrapbook.page.save.error');
    } else {
        reject('scrapbook.page.lock.error');
    }
}
scrapbook.Scrapbook.prototype.doSavePage = function(page: PageModel) {
    return new Promise((resolve, reject) => {
        http().post(`/scrapbook/${this._id}/pages`, JSON.stringify(page)).done(response => {
            const newPage = response.data;
            resolve(newPage);
        });
    });
}

scrapbook.Scrapbook.prototype.createNewPage = function(pageIndex) {
    return new Promise((resolve, reject) => {
        this.http.post(`/scrapbook/${this._id}/pages`, {'index': pageIndex})
        .then(response => {
            const newPage = response.data;
            const page = new scrapbook.Page(newPage);
            page.index = pageIndex;
            this.pages.splice(pageIndex, 0, page);
            resolve(page);
        })
        .catch(reject);
    });
}

scrapbook.Scrapbook.prototype.savePageOrder = function() {
    const pages = this.pages.all || [];
    const pageOrder = pages.map(p => {
        return {index: p.index, id: p.id};
    }).sort((p1, p2) => p1.index - p2.index).map(page => page.id);
    return new Promise((resolve, reject) => {
        this.http.post(`/scrapbook/${this._id}/pageOrder`, pageOrder)
        .then(resolve)
        .catch(error => this.handlePageUpsertResponse(error, resolve, reject));
    });
};

scrapbook.Scrapbook.prototype.savePage = function(pageIndex, ignoreLock = false) {
    const myPage = this.getPage(pageIndex);
    const pageId = myPage.id;
    let promiseModification;
    if(myPage) {
        promiseModification = new Promise((resolve, reject) => {
			const myPageToJson = myPage.toJSON()
            this.http.put(`/scrapbook/${this._id}/pages/${pageId}?tabid=${TAB_ID}`, {...myPageToJson, ignoreLock})
            .then(response => {
                const data = response.data;
                if(data.success) {
                    let indexOfPage = _.findIndex(this.pages.all, {'id': pageId});
                    const version = data.page.version;
                    this.pages[indexOfPage].version = version;
                    this.pages.all[indexOfPage].version = version;
                    this.guardObjectReset();
                    resolve(data);
                } else {
                    this.handlePageUpsertResponse(data, resolve, reject)
                }
            }).catch(error => this.handlePageUpsertResponse(error, resolve, reject));
        });
    } else {
        promiseModification = Promise.reject("scrapbook.page.does.not.exist"); // TODO JBE
    }
    return promiseModification;
};

scrapbook.Scrapbook.prototype.endPageModification = function(pageIndex) {
    let promiseModification;
    const myPage = this.getPage(pageIndex);
    const pageId = myPage.id;
	this.stopKeepAlive();
    if(myPage) {
        promiseModification = new Promise((resolve, reject) => {
            this.http.post(`/scrapbook/${this._id}/release-locks?tabid=${TAB_ID}`, {})
            .then(response => {
                myPage.lock = null;
                resolve(response);
            })
            .catch(error =>  this.handlePageUpsertResponse(error, resolve, reject));
        });
    } else {
        promiseModification = Promise.reject("scrapbook.page.does.not.exist");
    }
    return promiseModification;
};


scrapbook.Scrapbook.prototype.removeIcon = function(){
	this.icon = undefined;
	this.trigger('change');
};

scrapbook.UserFolder.prototype.api = {
	post: '/scrapbook/folder',
	put: '/scrapbook/folder/:_id',
	delete: '/scrapbook/folder/:_id'
};

scrapbook.UserFolder.prototype.toJSON = function(){
	return {
		title: this.title
	}
};

model.build = function(){
	this.makeModels(scrapbook);

	this.myScrapbooks = new scrapbook.Folder({
		name: 'myScrapbooks',
		get: '/scrapbook/list/listOwner'
	});
	this.sharedScrapbooks = new scrapbook.Folder({
		name: 'sharedScrapbooks',
		get: '/scrapbook/list/listShared'
	});
	this.trash = new scrapbook.Folder({
		name: 'trash',
		get: '/scrapbook/list/listTrashed'
	});

	this.trash.restore = function(){
		this.scrapbooks.selection().forEach(function(scrapbook){
			http().put('/scrapbook/' + scrapbook._id + '/recover').done(function(){
				model.myScrapbooks.scrapbooks.sync();
				model.sharedScrapbooks.scrapbooks.sync();
			});
		});
		this.scrapbooks.removeSelection();
	};

	this.myScrapbooks.collection(scrapbook.UserFolder, {
		sync: '/scrapbook/folder/list/all',
		removeSelection: function(){
			Collection.prototype.removeSelection.call(this);
		}
	});
};
