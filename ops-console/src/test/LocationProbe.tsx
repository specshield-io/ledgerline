import { useLocation } from "react-router";

/** Shows the current path and search, so tests can assert what the URL became. */
export function LocationProbe() {
  const location = useLocation();
  return <output data-testid="location">{`${location.pathname}${location.search}`}</output>;
}
