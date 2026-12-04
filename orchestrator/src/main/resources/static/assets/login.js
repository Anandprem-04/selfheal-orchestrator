// Fills the CSRF field from the XSRF-TOKEN cookie and shows the result of the last attempt.
(function () {
  "use strict";
  function cookie(name) {
    const match = document.cookie.split("; ").find(function (c) { return c.startsWith(name + "="); });
    return match ? decodeURIComponent(match.split("=")[1]) : "";
  }
  document.getElementById("csrf").value = cookie("XSRF-TOKEN");
  const params = new URLSearchParams(window.location.search);
  const box = document.getElementById("message");
  let text = "";
  if (params.has("error")) { text = "Wrong user name or password."; }
  if (params.has("locked")) { text = "Too many wrong passwords. This login is locked for 15 minutes."; }
  if (params.has("logout")) { text = "You are signed out."; }
  if (text) { box.textContent = text; box.hidden = false; }
})();
