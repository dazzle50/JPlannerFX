/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.storage;

import rjc.jplanner.Main;

/*************************************************************************************************/
/**************** Holds the XML labels used in saving & loading JPlannerFX files *****************/
/*************************************************************************************************/

public class XmlLabels
{
  public static final String VERSION                  = "1.0";
  public static final String ENCODING                 = "UTF-8";

  // 'JPlanner' labels
  public static final String FORMAT                   = Main.VERSION;
  public static final String XML_JPLANNER             = "JPlanner";
  public static final String XML_FORMAT               = "format";
  public static final String XML_SAVEUSER             = "saved-by";
  public static final String XML_SAVEWHEN             = "saved-when";
  public static final String XML_SAVENAME             = "saved-name";
  public static final String XML_SAVEWHERE            = "saved-where";

  // 'plan' labels
  public static final String XML_DAY_DATA             = "days-data";
  public static final String XML_CAL_DATA             = "calendars-data";
  public static final String XML_RES_DATA             = "resources-data";
  public static final String XML_TASK_DATA            = "tasks-data";
  public static final String XML_PLAN_DATA            = "plan-data";
  public static final String XML_TITLE                = "title";
  public static final String XML_START                = "start";
  public static final String XML_DT_FORMAT            = "datetime-format";
  public static final String XML_D_FORMAT             = "date-format";
  public static final String XML_NOTES                = "notes";

  // 'calendar' labels
  public static final String XML_CALENDAR             = "calendar";
  public static final String XML_CALENDAR_UNSET       = "calendar-unset";       // explicit absence of a default when calendars exist
  public static final String XML_ID                   = "id";
  public static final String XML_NAME                 = "name";
  public static final String XML_ANCHOR               = "anchor";
  public static final String XML_NORMAL               = "normal";
  public static final String XML_DAY                  = "day";
  public static final String XML_EXCEPTION            = "exception";
  public static final String XML_DATE                 = "date";

  // 'resource' labels
  public static final String XML_COUNT                = "count";
  public static final String XML_RESOURCE             = "resource";
  public static final String XML_INITIALS             = "initials";
  public static final String XML_ORG                  = "org";
  public static final String XML_GROUP                = "group";
  public static final String XML_ROLE                 = "role";
  public static final String XML_ALIAS                = "alias";
  public static final String XML_END                  = "end";
  public static final String XML_AVAIL                = "availability";
  public static final String XML_COST                 = "cost";
  public static final String XML_COMMENT              = "comment";

  // 'day' labels
  public static final String XML_WORK                 = "work";
  public static final String XML_PERIOD               = "period";

  // 'task' labels
  public static final String XML_TASK                 = "task";
  public static final String XML_PREDECESSORS         = "predecessors";
  public static final String XML_PREDS                = "preds";
  public static final String XML_DURATION             = "duration";
  public static final String XML_RESOURCES            = "resources";
  public static final String XML_TYPE                 = "type";
  public static final String XML_PRIORITY             = "priority";
  public static final String XML_DEADLINE             = "deadline";
  public static final String XML_INDENT               = "indent";
  public static final String XML_ROUNDING             = "rounding";

  // 'schedule results' labels
  public static final String XML_SCHEDULE_RESULTS     = "schedule-results";     // retained schedule section
  public static final String XML_TASK_RESULT          = "task-result";          // retained leaf or summary result keyed by task id
  public static final String XML_ALLOCATION           = "allocation";           // measured row with calendar-backed bounds
  public static final String XML_VERSION              = "version";              // schedule results format version
  public static final String XML_OUTCOME              = "outcome";              // retained schedule outcome
  public static final String XML_OUT_OF_DATE          = "out-of-date";          // whether the retained results are stale
  public static final String XML_REASON               = "reason";               // reason for the schedule outcome
  public static final String XML_ALLOCATIONS_MEASURED = "allocations-measured"; // whether the result includes allocation measurements
  public static final String XML_ROUNDED_END          = "rounded-end";          // task finish after rounding
  public static final String XML_START_STATUS         = "start-status";         // task start status
  public static final String XML_END_STATUS           = "end-status";           // task finish status
  public static final String XML_DURATION_UNIT        = "duration-unit";        // calculated duration unit
  public static final String XML_WORK_MILLIS          = "work-millis";          // calculated work in milliseconds
  public static final String XML_WORK_DAYS            = "work-days";            // calculated work in equivalent days
  public static final String XML_WARNINGS             = "warnings";             // task warning codes
  public static final String XML_TASK_ID              = "task-id";              // allocation task id
  public static final String XML_RESOURCE_ID          = "resource-id";          // allocation resource id
  public static final String XML_START_MILLIS         = "start-millis";         // first occupied instant in serial milliseconds
  public static final String XML_END_MILLIS           = "end-millis";           // exclusive end of the last occupied period
  public static final String XML_QUANTITY             = "quantity";             // allocated resource quantity

  // 'display' labels
  public static final String XML_DISPLAY_DATA         = "display-data";
  public static final String XML_WINDOW               = "window";
  public static final String XML_X                    = "x";
  public static final String XML_Y                    = "y";
  public static final String XML_TAB                  = "tab";
  public static final String XML_TASKS_TABLE          = "tasks-table";
  public static final String XML_RESOURCES_TABLE      = "resources-table";
  public static final String XML_CALENDARS_TABLE      = "calendars-table";
  public static final String XML_DAYTYPES_TABLE       = "days-table";
  public static final String XML_COLUMNS              = "columns";
  public static final String XML_COLUMN               = "column";
  public static final String XML_ROWS                 = "rows";
  public static final String XML_ROW                  = "row";
  public static final String XML_WIDTH                = "width";
  public static final String XML_HEIGHT               = "height";
  public static final String XML_GANTT                = "gantt";
  public static final String XML_SCALE                = "scale";
  public static final String XML_INTERVAL             = "interval";
  public static final String XML_MSPP                 = "mspp";
  public static final String XML_NONWORKING           = "nonworking";
  public static final String XML_CURRENT              = "current";
  public static final String XML_STRETCH              = "stretch";
  public static final String XML_SPLITTER             = "splitter";
  public static final String XML_COLLAPSED            = "collapsed";
  public static final String XML_POSITION             = "position";
  public static final String XML_UNDOSTACK            = "undostack";
  public static final String XML_VISIBLE              = "visible";
  public static final String XML_SCROLL               = "scroll";
  public static final String XML_SELECTED             = "selected";
}
