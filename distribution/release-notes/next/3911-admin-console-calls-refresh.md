---
type: fix
area: Admin Console
---
- Calls page: the list of calls no longer stops refreshing. The first call after a start of Membrane often made the refresh fail, and the page did not update again until it was reloaded. A failed refresh is now retried after 5 seconds, so the page also recovers after Membrane was restarted. A page past the last remaining call no longer makes the refresh fail: the table moves to the last page that has calls [#3911](https://github.com/membrane/api-gateway/pull/3911)
- Calls page: pressing Enter in Text Search no longer reloads the page and empties the field, and the search no longer lags one keystroke behind. Reload data now loads at once instead of waiting for the next call. Unchecking Auto Reload now stops the refresh; before, the list kept updating. "Processing..." is no longer shown all the time [#3911](https://github.com/membrane/api-gateway/pull/3911)
