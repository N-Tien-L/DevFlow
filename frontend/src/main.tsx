import React from 'react';
import ReactDOM from 'react-dom/client';
import { createBrowserRouter, RouterProvider } from 'react-router-dom';
import App from './App';
import './index.css';
import { initializeAppearance } from './components/common/appearance';
import { PageFailure } from './components/common/PageBoundary';

initializeAppearance();

// A data router can hold back the Back button while a task has unsaved changes. App keeps its own <Routes>.
const router = createBrowserRouter([{ path: '*', element: <App />, errorElement: <PageFailure /> }]);

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <RouterProvider router={router} />
  </React.StrictMode>,
);
