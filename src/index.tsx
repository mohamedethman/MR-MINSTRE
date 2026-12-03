import React from "react";
import ReactDOM from "react-dom/client";
import App from "./App";
import "./index.css";
import { installImageFallback } from "./utils/imageFallback";

installImageFallback();

const root = ReactDOM.createRoot(
  document.getElementById("root") as HTMLElement
);
root.render(
  <React.StrictMode>
    <App />
  </React.StrictMode>
);
