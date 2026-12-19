// Set by the page on this script's tag: the Content-Security-Policy of the admin console blocks inline scripts.
var relativeRootPath = document.currentScript.dataset.relativeRootPath;

var membrane = function() {

	runningDataLoadCall = null;

	function getIEVersion() {
		let version = -1;

		if (navigator.appName === 'Microsoft Internet Explorer') {
			const ua = navigator.userAgent;
			const re = new RegExp("MSIE ([0-9]+[\.0-9]*)");
			if (re.exec(ua) != null)
				version = parseFloat( RegExp.$1 );
		}

		return version;
	}

	function isIE() {
		return (/msie|trident/i).test(navigator.userAgent);
	}

	// DataTables writes cells with innerHTML, so recorded traffic must be escaped before it is rendered.
	function escapeHtml(s) {
		return $('<div>').text(s == null ? '' : String(s)).html();
	}

	function createLink(href, content, params) {
		var i,
		    url = encodeURI(href);
		
		if (params) {
			for (i = 0; i < params.length; i++) {
				if (i === 0) {
					url += "?";
				} else {
					url += "&";
				}
				url += params[i][0]+"="+encodeURIComponent(params[i][1]);
			}			
		}
		
		return '<a href="'+url+'">'+escapeHtml(content)+'</a>';
	}
	
	function loadExchange(exchangeId) {	
		var exchangeUrl = relativeRootPath + '/admin/rest/exchanges/'+exchangeId,

			responseBodyUrl = exchangeUrl+'/response/body',
			responseRawUrl = exchangeUrl+'/response/raw',
			responseBodyBeautifiedUrl = relativeRootPath + '/admin/web/exchanges/'+exchangeId+'/response/body',
			responseHeaderUrl = exchangeUrl+'/response/header',
	
			requestBodyUrl = exchangeUrl+'/request/body',
			requestRawUrl = exchangeUrl+'/request/raw',
			requestBodyBeautifiedUrl = relativeRootPath + '/admin/web/exchanges/'+exchangeId+'/request/body',
			requestHeaderUrl = exchangeUrl+'/request/header';

		function getHeaderTableConfiguration(url) {		
		  return {
				  'bJQueryUI': true,
				  "bFilter": false,
				  "bInfo": false,
				  "bPaginate": false,
				  "bServerSide": true,
				  "sAjaxSource": url,
				  "sAjaxDataProp": "headers",
				  "aoColumns": [
				                { "mDataProp": "name" },
				                { "mDataProp": "value" }
				              ],
				  "aoColumnDefs": [{ "fnRender": function ( o, v ) { return escapeHtml(v); }, "aTargets": [ 0, 1 ] }],
		    "fnServerData": function ( sSource, aoData, fnCallback ) {
		        $.ajax( {            	  
		          "dataType": 'json', 
		          "type": "GET", 
		          "url": sSource, 
		          "data": [], 
		          "success": function(data) {   
		          	data.sEcho = aoData.sEcho;
		          	data.iTotalRecords = data.headers.length;
		          	data.iTotalDisplayRecords = data.headers.length;
		          	fnCallback(data);
		          }
		        } );
		      }		              
		  	};
		}
		
		function getMetaTableConfiguration(propsFunc) {
			return {
				  'bJQueryUI': true,
				  "bFilter": false,
				  "bInfo": false,
				  "bPaginate": false,
				  "bServerSide": true,
				  "sAjaxSource": exchangeUrl,
	  		      "fnServerData": function ( sSource, aoData, fnCallback ) {
				        $.ajax( {            	  
				          "dataType": 'json', 
				          "type": "GET", 
				          "url": sSource, 
				          "data": [], 
				          "success": function(data) {
				        	fnCallback({
				        		sEcho:aoData.sEcho,
				        		aaData: propsFunc(data),
				        		iTotalRecords:propsFunc(data).length, 
				        		iTotalDisplayRecords:propsFunc(data).length
				        	});
				          }
				        } );
				    }		              
		  	}
		}

		function loadText(selector, url) {			
			$.get(url, function(resp) {
				if (isIE()  && getIEVersion()) {
					document.getElementById(selector.substring(1)).innerText = resp;
				} else {
					$(selector).text(resp);
				}
			}, 'text');				
		}
		
		function setHTML(selector, html) {
				if (isIE()  && getIEVersion()) {
					document.getElementById(selector.substring(1)).innerHTML = html.replace(/> /g, ">&nbsp;");
				} else {
			$(selector).html(html);
			}
		}
		
		$('#request-download-button').button({icons: {primary:'ui-icon-circle-arrow-s'}}).attr('href', requestBodyUrl);
		$('#response-download-button').button({icons: {primary:'ui-icon-circle-arrow-s'}}).attr('href', responseBodyUrl);

		$.get(exchangeUrl, function(exc) {
			function isXMLContentType(s) {
				return s === 'text/xml' || (s.indexOf('application/') === 0 && s.indexOf('xml', s.length - 3) !== -1);
			}
			
			if (isXMLContentType(exc.respContentType)) {
				$.get(responseBodyBeautifiedUrl, function(resp) {
					setHTML('#response-body', resp);
				});
			} else {
				loadText('#response-body', responseBodyUrl);
			}	
			
			if (isXMLContentType(exc.reqContentType)) {
				$.get(requestBodyBeautifiedUrl, function(resp) {
					setHTML('#request-body', resp);
				});
			} else {
				loadText('#request-body', requestBodyUrl);
			}
			
			if (exc.nodeStatusCodes) {
				$('#node-status').attr('style', '');
			}
		}, 'json');

		$('#request-meta').dataTable(getMetaTableConfiguration(function(data) {
			var linkToTarget = data.method==="GET" && /^https?:\/\//i.test(data.targetUrl);
		return [
		   ["Time", escapeHtml(data.time)],
		   ["Method", escapeHtml(data.method)],
   		   // targetUrl is not encoded by the server. jQuery's attr() lets the browser escape it for the href attribute.
   		   ["Path", linkToTarget?$('<a>').attr('href', data.targetUrl).text(data.path)[0].outerHTML:escapeHtml(data.path)],
		   ["Proxy", createLink(relativeRootPath + '/admin/service-proxy/show', data.proxy, [['name',data.identifier]])],
		   ["Client", createLink(relativeRootPath + '/admin/calls',  data.client, [['client', data.client]])],
		   ["Content Type", escapeHtml(data.reqContentType)],
		   ["Length", escapeHtml(data.reqContentLength)]
		];}));
		$('#request-node-status').dataTable(getMetaTableConfiguration(function(data) {
			var res = [];
			for (var i = 0; i < data.destinations.length; i++) {
				var status = "";
				if (data.nodeExceptions && i < data.nodeExceptions.length && data.nodeExceptions[i])
					status = $('<div>').text(data.nodeExceptions[i]).html();
				else if (data.nodeStatusCodes && i < data.nodeStatusCodes.length && data.nodeStatusCodes[i])
					status = data.nodeStatusCodes[i];
				res.push([$('<div>').text(data.destinations[i]).html(), status]);
			}
			return res;
		}));
		$('#request-headers').dataTable(getHeaderTableConfiguration(requestHeaderUrl));
		loadText('#request-raw', requestRawUrl);
		
		$('#response-meta').dataTable(getMetaTableConfiguration(function(data) { return [
		   ["Status Code", escapeHtml(data.statusCode)],
		   ["Target", escapeHtml(data.targetUrl)],
		   ["Content Type", escapeHtml(data.respContentType)],
		   ["Length", escapeHtml(data.respContentLength)],
		   ["Duration", escapeHtml(data.duration)]
		];}));
		$('#response-headers').dataTable(getHeaderTableConfiguration(responseHeaderUrl));	
		loadText('#response-raw', responseRawUrl);
	}

	function onFilterUpdate() {
		membrane.lastMod=0;
		membrane.messageTable.fnDraw();
	}

	return {
		createLink:createLink,
		escapeHtml:escapeHtml,
		loadExchange:loadExchange,
		onFilterUpdate:onFilterUpdate,
	}
}();

$(function() {
	
	// initialize at the beginning
	membrane.lastMod = 0;

	$('#proxy-rules-table, #interceptor-table, #statistics-table, #stream-pumps-table, #statuscode-table' ).dataTable({
	  'bJQueryUI': true,
	  'sPaginationType': 'full_numbers'
	});
	
	$('.balancersTable, .clustersTable, .sessionsTable, .nodesTable').dataTable({'bJQueryUI': true, 'bPaginate': false});
	
	$('#clients-table').dataTable({		
		  'bJQueryUI': true,
		  "sPaginationType": 'full_numbers',
		  "bFilter": false,
		  "bInfo": true,
		  "bServerSide": true,
		  "sAjaxSource": relativeRootPath + '/admin/rest/clients',
		  "sAjaxDataProp": "clients",
		  "aoColumns": [
		                { "mDataProp": "name" },
		                { "mDataProp": "count" },
		                { "mDataProp": "min" },
		                { "mDataProp": "max" },
		                { "mDataProp": "avg" }
		              ],
		  "aoColumnDefs": [ 
		           {
		               "fnRender": function ( o, v ) {
		                   return membrane.createLink(relativeRootPath + '/admin/calls', v, [['client', v]]);
		               },
		               "aTargets": [ 0 ]
		           }],
			"fnServerData": function ( sSource, aoData, fnCallback ) {
		      	  function getParam(name) {
		      		  function byName(it) {
		      			  return it.name === name;
		      		  }
		      		  return $.grep(aoData, byName)[0].value;
		      	  }
				
			    $.ajax( {            	  
			      "dataType": 'json', 
			      "type": "GET", 
			      "url": sSource, 
	              "data": [{name:'offset', value:getParam('iDisplayStart')},
	                       {name:'max', value:getParam('iDisplayLength')},
	                       {name:'sort', value:getParam('mDataProp_'+getParam('iSortCol_0'))},
	                       {name:'order', value:getParam('sSortDir_0')}], 
			      "success": function(data) {   
			      	data.sEcho = aoData.sEcho;
			      	data.iTotalRecords = data.total;
			      	data.iTotalDisplayRecords = data.total;
			      	fnCallback(data);
			      }
			    } );
			  }		              
  	});
	
	$('#fwdrules-table').dataTable({
		  'bJQueryUI': true,
		  'sPaginationType': 'full_numbers',
		  'iDisplayLength' : 25,
		  "bProcessing": true,
		  "bServerSide": true,
		  "bDestroy":true,
		  "sAjaxSource": relativeRootPath + '/admin/rest/proxies',
		  "sAjaxDataProp": "proxies",
		  "aoColumns": [
		                { "mDataProp": "order" },
		                { "mDataProp": "name" },
		                { "mDataProp": "listenPort" },
		                { "mDataProp": "virtualHost" },
		                { "mDataProp": "method" },
		                { "mDataProp": "path" },
		                { "mDataProp": "targetHost" },
		                { "mDataProp": "targetPort" },
		                { "mDataProp": "count" },
		                { "mDataProp": "actions" }
		              ],
		  "aoColumnDefs": [ 
	           {
	               "fnRender": function ( o, v ) {
	            	   r = membrane.createLink(relativeRootPath + '/admin/service-proxy/show', v, [['name',o.aData.identifier]]);
	            	   if (!o.aData['active']) {
	            	     error = o.aData['error'];
	            	     if (!error)
	            	     	error = "";
	            	     r = r + " " + '<span class="proxy-state ui-icon ui-icon-alert" title="This service is not active: ' + error.replace(/"/g, "&quot;") + '. Click &quot;play&quot; to retry."></span>';
	            	   }
	            	   return r;
	               },
	               "aTargets": [ 1 ]
	           },
	           {
	               "fnRender": function ( o, v ) {
	               		r = "";
	            		if (v['delete']) {
	            			r += '<form class="mb-post-action" method="POST" action="'+v['delete']+'"><button type="submit" title="Delete"><span class="ui-icon ui-icon-trash"></span></button></form>';
	           			}
	           			if (v['start']) {
	            			r += '<form class="mb-post-action" method="POST" action="'+v['start']+'"><button type="submit" title="Start"><span class="ui-icon ui-icon-play"></span></button></form>';
	         			}
						return r;
	               },
	               "aTargets": [ 9 ]
	           }
		  ],
         "fnServerData": function ( sSource, aoData, fnCallback ) {
      	  function getParam(name) {
      		  function byName(it) {
      			  return it.name === name;
      		  }
      		  return $.grep(aoData, byName)[0].value;
      	  }
      	  
            $.ajax( {            	  
              "dataType": 'json', 
              "type": "GET", 
              "url": sSource, 
              "data": [{name:'offset', value:getParam('iDisplayStart')},
                       {name:'max', value:getParam('iDisplayLength')},
                       {name:'sort', value:getParam('mDataProp_'+getParam('iSortCol_0'))},
                       {name:'order', value:getParam('sSortDir_0')}], 
              "success": function(data) {   
              	data.sEcho = aoData.sEcho;
              	data.iTotalRecords = data.total;
              	data.iTotalDisplayRecords = data.total;
              	fnCallback(data);
              }
            } );
          }		              
	});

	$('.hovericon').on('hover',
		function(){ $(this).addClass('ui-state-hover'); }, 
		function(){ $(this).removeClass('ui-state-hover'); }
	);
	$('.hovericon').on('click', function(){ $(this).toggleClass('ui-state-active'); });
	$('.icons').append(' <a href="#">Toggle text</a>').find('a').on('click', function(){ $('.icon-collection li span.text').toggle(); return false; }).trigger('click');

	// Lets the browser wrap URLs and content types after '/', '?', '&' and '+' instead of anywhere.
	function breakable(s) {
		if (s === null || s === undefined)
			return '';
		return $.map(String(s).split(/(?<=[\/?&+])/), membrane.escapeHtml).join("<wbr/>");
	}

	// The one pending refresh of the Calls table. Every load clears it, so an old timer cannot replace a newer load.
	var refreshTimer = null;

	membrane.messageTable = $('#message-stat-table').dataTable({
		  "aaSorting": [[0,'desc']],
		  "bFilter": false,		  
		  'bJQueryUI': true,
		  'sPaginationType': 'full_numbers',
		  'iDisplayLength' : 25,
		  "bProcessing": true,
		  "bServerSide": true,
		  "bDestroy":true,
		  "sAjaxSource": relativeRootPath + '/admin/rest/exchanges',
		  "sAjaxDataProp": "exchanges",
		  "aoColumnDefs": [ 
	           {
	               "fnRender": function ( o, v ) {
	            	   return membrane.createLink(relativeRootPath + '/admin/call', v, [['id',o.aData.id]]);
	               },
	               "aTargets": [ 0 ]
	           },
	           {
	               "fnRender": function ( o, v ) {
	            	   return membrane.createLink(relativeRootPath + '/admin/service-proxy/show', v, [['name',o.aData.identifier]]);
	               },
	               "aTargets": [ 2 ]
	           },
	           {
	               "fnRender": function ( o, v ) {
	            	   return breakable(v);
	               },
	               "aTargets": [ 4, 6, 7, 9 ]
	           },
	           {
	               "fnRender": function ( o, v ) {
	            	   return membrane.escapeHtml(v);
	               },
	               "aTargets": [ 1, 3, 5, 8, 10, 11 ]
	           }
		  ],
		  "bAutoWidth": false,
		  "aoColumns": [
		                { "mDataProp": "time", "sClass": "mb-col-time" },
		                { "mDataProp": "statusCode", "sClass": "mb-col-nowrap" },
		                { "mDataProp": "proxy", "sClass": "mb-col-proxy" },
		                { "mDataProp": "method", "sClass": "mb-col-nowrap" },
		                { "mDataProp": "path", "sClass": "mb-col-url" },
		                { "mDataProp": "client", "sClass": "mb-col-nowrap" },
		                { "mDataProp": "target", "sClass": "mb-col-url" },
		                { "mDataProp": "reqContentType", "sClass": "mb-col-type" },
		                { "mDataProp": "reqContentLength", "sClass": "mb-col-number" },
		                { "mDataProp": "respContentType", "sClass": "mb-col-type" },
		                { "mDataProp": "respContentLength", "sClass": "mb-col-number" },
		                { "mDataProp": "duration", "sClass": "mb-col-number" }
		              ],
          "fnServerData": function ( sSource, aoData, fnCallback, oSettings ) {
        	  var queryData = [{name:'offset', value:getParam('iDisplayStart')}, 
                          {name:'max', value:getParam('iDisplayLength')},
                          {name:'sort', value:getParam('mDataProp_'+getParam('iSortCol_0'))},
                          {name:'order', value:getParam('sSortDir_0')}];
        	  
        	  function addFilterProps(name) {
        		  if ($("#message-filter-"+name).val()!=='*') {
        			  queryData.push({name:name, value:$("#message-filter-"+name).val()});
        		  }
        	  }
        	  
        	  function getParam(name) {
        		  function byName(it) {
        			  return it.name === name;
        		  }
        		  return $.grep(aoData, byName)[0].value;
        	  }
        	  
        	  addFilterProps('statuscode');
        	  addFilterProps('method');
        	  addFilterProps('proxy');
        	  addFilterProps('client');
        	  addFilterProps('target');
        	  addFilterProps('reqcontenttype');
        	  addFilterProps('respcontenttype');
			  if ($("#message-filter-search").val() !== '') {
			      addFilterProps('search');
			  }

        	  var queryKey = JSON.stringify(queryData)
        	  if (membrane.lastQuery && queryKey !== membrane.lastQuery) {
        	      membrane.lastMod = 0; // if the queryKey changed, we need to reload the page immediately
        	  }
        	  membrane.lastQuery = queryKey;
        	  var waitsForModification = membrane.lastMod !== 0;
        	  if (waitsForModification) {
        	      // this request waits for the next change on the server; nothing is being loaded yet
        	      this.oApi._fnProcessingDisplay(oSettings, false);
        	  }
        	  queryData.push({name:'waitForModification', value:membrane.lastMod});

        	  window.clearTimeout(refreshTimer);
        	  if (runningDataLoadCall != null) {
        	      runningDataLoadCall.abort();
        	  }
			  runningDataLoadCall = $.ajax( {
                "dataType": 'json', 
                "type": "GET", 
                "url": sSource, 
                "data": queryData, 
                "success": function(data) {
                	data.sEcho = aoData.sEcho;
                	data.iTotalRecords = data.total;
                	data.iTotalDisplayRecords = data.total;
                	membrane.lastMod = data.lastModified;
                	addNewFilterOptions(data.exchanges);
                	fnCallback(data);
                	if (getParam('iDisplayStart') > 0 && getParam('iDisplayStart') >= data.total) {
                		// the calls of this page are gone, e.g. after a restart: load the last page that has calls,
                		// whose request schedules the next update itself
                		oSettings.oInstance.fnPageChange('last');
                		return;
                	}
                	scheduleRefresh(1000);
                },
                "error": function(xhr, textStatus) {
                	if (textStatus !== 'abort') { // a newer request replaced this one and schedules the next update itself
                		oSettings.oInstance.oApi._fnProcessingDisplay(oSettings, false); // nothing is loading until the retry
                		scheduleRefresh(5000);
                	}
                }
              } );
			  runningDataLoadCall.waitsForModification = waitsForModification;
            }		              
	});
			
	$('#tabs li').on('hover',
    	    function () {
    	    	    $(this).addClass("ui-state-hover");
    	    },
    	    function () {
    	    	    $(this).removeClass("ui-state-hover");
    	    }
    );
    
    $('.mb-button').button();

	$('#reload-data-button').on('click', function() {
		membrane.lastMod = 0; // load now instead of waiting for the next change
		updateCallsTable();
	});

	$('#reload-data-checkbox').on('change', function() {
		if ($('#reload-data-checkbox').prop('checked')) {
			updateCallsTablePeriodically();
		} else if (runningDataLoadCall != null && runningDataLoadCall.waitsForModification) {
			// a request waiting for the next change would redraw the table; a load that is running finishes
			runningDataLoadCall.abort();
		}
	});

	// The options of the filter selects are rendered with the page. Add the values of the calls on the current page of
	// results; calls hidden by the filters or on other pages are only picked up when the page is reloaded.
	function addNewFilterOptions(exchanges) {
		$.each(exchanges, function(i, exc) {
			addFilterOption('method', exc.method);
			addFilterOption('statuscode', exc.statusCode);
			addFilterOption('proxy', exc.proxy);
			addFilterOption('client', exc.client);
			addFilterOption('target', exc.target === null ? '' : exc.target);
			addFilterOption('reqcontenttype', exc.reqContentType === null ? '' : exc.reqContentType);
			if (exc.statusCode !== null) { // no response yet while the call is in progress
				addFilterOption('respcontenttype', exc.respContentType === null ? '' : exc.respContentType);
			}
		});
	}

	function addFilterOption(name, value) {
		var select = document.getElementById('message-filter-' + name);
		if (!select || value === null || value === undefined) {
			return;
		}
		value = String(value);
		var before = null;
		for (var i = 1; i < select.options.length; i++) { // options[0] is '*'
			var existing = select.options[i].value;
			if (existing === value) {
				return;
			}
			if (before === null && (name === 'statuscode' ? Number(existing) > Number(value) : existing > value)) {
				before = select.options[i];
			}
		}
		// new Option() sets the label as text: values come from the calls and must not be parsed as HTML
		select.add(new Option(value === '' ? 'undefined' : value, value), before);
	}

	function updateCallsTable() {
		$('#message-stat-table').dataTable()._fnAjaxUpdate();
	}

	function scheduleRefresh(delay) {
		window.clearTimeout(refreshTimer);
		refreshTimer = window.setTimeout(updateCallsTablePeriodically, delay);
	}

	function updateCallsTablePeriodically() {
		if ($('#reload-data-checkbox').prop('checked')) {
			updateCallsTable();
		}
	}

	$('#subtab, #exchangeTab, #requestContentTab, #responseContentTab').tabs();
	if ($('#exchangeTab').length) {
		membrane.loadExchange($('#exchangeTab').data('exchangeId'));
	}

	// Calls filter
	$('form.mb-filters').on('submit', function() {
		membrane.onFilterUpdate();
		return false;
	});
	$('#message-filter-search').on('input', membrane.onFilterUpdate);
	$('form.mb-filters select').on('change', membrane.onFilterUpdate);

	// Interceptor boxes of the service proxy page: icons on hover, the long description on expand
	$('.mb-interceptor-icons').hide();
	$('.mb-interceptor').on('mouseenter', function() {
		$(this).children('.mb-interceptor-icons').show();
	}).on('mouseleave', function() {
		$(this).children('.mb-interceptor-icons').hide();
	});
	$('.mb-interceptor-expand, .mb-interceptor-collapse').css('cursor', 'pointer');
	$('.mb-interceptor-long, .mb-interceptor-collapse').hide();
	$('.mb-interceptor-expand, .mb-interceptor-more').on('click', function() {
		toggleInterceptorDescription($(this).closest('.mb-interceptor'), true);
	});
	$('.mb-interceptor-collapse').on('click', function() {
		toggleInterceptorDescription($(this).closest('.mb-interceptor'), false);
	});

	function toggleInterceptorDescription(box, expand) {
		box.find('.mb-interceptor-short').toggle(!expand);
		box.find('.mb-interceptor-long').slideToggle(500);
		box.find('.mb-interceptor-expand').toggle(!expand);
		box.find('.mb-interceptor-collapse').toggle(expand);
	}

    $('form').validationEngine('attach', {promptPosition : 'bottomRight', scroll: false});
    $('form').on('submit', function() {
		return this.validationEngine('validate');
    });			
});
