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

package rjc.jplanner.plan.resources;

import rjc.jplanner.plan.calendars.Calendar;
import rjc.table.Utils;
import rjc.table.data.types.Date;
import rjc.table.data.types.DateTime;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/************************************* Single plan resource **************************************/
/*************************************************************************************************/

public class Resource
{
  private String   m_initials;     // must be unique across all resources in model
  private String   m_name;         // free text
  private String   m_org;          // free text
  private String   m_group;        // free text
  private String   m_role;         // free text
  private String   m_alias;        // free text
  private Date     m_start;        // date availability starts inclusive
  private Date     m_end;          // date availability end inclusive
  private int      m_available100; // available quantity in hundredths
  private double   m_cost;         // cost TODO
  private Calendar m_calendar;     // calendar for resource
  private String   m_comment;      // free text

  public enum FIELD
  {
    Initials, Name, Organisation, Group, Role, Alias, Start, End, Available, Cost, Calendar, Comment, MAX
  }

  // scheduling inputs affected by activating or clearing a resource
  public record InitialsInputs( String initials, Date start, Date end, int available100, Calendar calendar )
  {
  }

  /*************************************** getInitialsInputs *************************************/
  public InitialsInputs getInitialsInputs()
  {
    // capture availability exactly, including the distinction between entered and missing dates
    return new InitialsInputs( m_initials, m_start, m_end, m_available100, m_calendar );
  }

  /************************************* restoreInitialsInputs ***********************************/
  void restoreInitialsInputs( InitialsInputs inputs )
  {
    // restore saved fields together so date validation and activation defaults do not depend on replay order
    m_initials = inputs.initials();
    m_start = inputs.start();
    m_end = inputs.end();
    m_available100 = inputs.available100();
    m_calendar = inputs.calendar();
  }

  /**************************************** constructor ******************************************/
  public Resource()
  {
    // construct blank resource
  }

  /**************************************** toStringShort ****************************************/
  public String toStringShort()
  {
    // short string summary
    return Utils.name( this ) + "[" + m_initials + "]";
  }

  /****************************************** toString *******************************************/
  @Override
  public String toString()
  {
    // string summary
    return Utils.name( this ) + "[" + m_initials + ", " + m_name + ", " + m_org + ", " + m_group + ", " + m_role + ", "
        + m_alias + ", " + m_start + ", " + m_end + ", " + getAvailable() + "]";
  }

  /***************************************** getInitials *****************************************/
  public String getInitials()
  {
    return m_initials;
  }

  /****************************************** getStart *******************************************/
  public DateTime getStart()
  {
    // return date-time when this resource starts being available
    if ( m_start == null )
      return DateTime.MIN_VALUE;
    return DateTime.of( m_start, Time.MIN_VALUE );
  }

  /******************************************* getEnd ********************************************/
  public DateTime getEnd()
  {
    // return date-time when this resource stops being available
    if ( m_end == null )
      return DateTime.MAX_VALUE;
    return DateTime.of( m_end, Time.MAX_VALUE );
  }

  /***************************************** getCalendar *****************************************/
  public Calendar getCalendar()
  {
    // return resource calendar
    return m_calendar;
  }

  /**************************************** getAvailable *****************************************/
  public double getAvailable()
  {
    // return the available quantity for the table and XML
    return m_available100 / 100.0;
  }

  /************************************* getAvailableHundredths **********************************/
  public int getAvailableHundredths()
  {
    // return the exact capacity used by the scheduler
    return m_available100;
  }

  /******************************************* getValue ******************************************/
  public Object getValue( int field )
  {
    // return value for the different fields
    switch ( FIELD.values()[field] )
    {
      case Initials:
        return m_initials;
      case Name:
        return m_name;
      case Organisation:
        return m_org;
      case Group:
        return m_group;
      case Role:
        return m_role;
      case Alias:
        return m_alias;
      case Start:
        return m_start;
      case End:
        return m_end;
      case Available:
        return getAvailable();
      case Calendar:
        return m_calendar;
      case Comment:
        return m_comment;
      case Cost:
        return m_cost;
      default:
        throw new IllegalArgumentException( "Unrecognised field " + field );
    }
  }

  /******************************************* isBlank *******************************************/
  public boolean isBlank()
  {
    // resource record is blank if initials are null
    return m_initials == null;
  }

  /****************************************** setValue *******************************************/
  public String setValue( int field, Object newValue, boolean commit )
  {
    // set/check field value and return null if successful/possible
    switch ( FIELD.values()[field] )
    {
      case Initials:
        // new value can be of any type, including null
        if ( newValue == null )
        {
          if ( commit )
            m_initials = null;
          return null;
        }
        String newInitials = Utils.clean( newValue.toString() );
        if ( newInitials.length() < 1 || newInitials.length() > 20 )
          return "Initials length not between 1 and 20 characters";
        if ( commit )
          m_initials = newInitials;
        return null;

      case Alias:
        // new value can be of any type
        String newAlias = newValue == null ? "" : Utils.clean( newValue.toString() );
        if ( newAlias.length() > 50 )
          return "Alias too long (max 50 characters)";
        if ( commit )
          m_alias = newAlias;
        return null;

      case Group:
        // new value can be of any type
        String newGroup = newValue == null ? "" : Utils.clean( newValue.toString() );
        if ( newGroup.length() > 50 )
          return "Group too long (max 50 characters)";
        if ( commit )
          m_group = newGroup;
        return null;

      case Name:
        // new value can be of any type
        String newName = newValue == null ? "" : Utils.clean( newValue.toString() );
        if ( newName.length() > 50 )
          return "Name too long (max 50 characters)";
        if ( commit )
          m_name = newName;
        return null;

      case Organisation:
        // new value can be of any type
        String newOrg = newValue == null ? "" : Utils.clean( newValue.toString() );
        if ( newOrg.length() > 50 )
          return "Organisation too long (max 50 characters)";
        if ( commit )
          m_org = newOrg;
        return null;

      case Role:
        // new value can be of any type
        String newRole = newValue == null ? "" : Utils.clean( newValue.toString() );
        if ( newRole.length() > 50 )
          return "Role too long (max 50 characters)";
        if ( commit )
          m_role = newRole;
        return null;

      case Start:
        // check new value is date or null
        if ( newValue == null )
        {
          if ( commit )
            m_start = null;
          return null;
        }
        if ( newValue instanceof Date date )
        {
          if ( m_end != null && m_end.getEpochDay() < date.getEpochDay() )
            return "Start must be before or equal to end date";
          if ( commit )
            m_start = date;
          return null;
        }
        return "Not Date: " + Utils.objectsString( newValue );

      case End:
        // check new value is date or null
        if ( newValue == null )
        {
          if ( commit )
            m_end = null;
          return null;
        }
        if ( newValue instanceof Date date )
        {
          if ( m_start != null && m_start.getEpochDay() > date.getEpochDay() )
            return "End must be after or equal to start date";
          if ( commit )
            m_end = date;
          return null;
        }
        return "Not Date: " + Utils.objectsString( newValue );

      case Available:
        // accept only finite capacities in the supported range and precision
        if ( newValue instanceof Number num )
        {
          double avail = num.doubleValue();
          if ( !Double.isFinite( avail ) || avail < 0 || avail > 99999.99 )
            return "Value not between 0 and 99999.99";

          int hundredths = (int) Math.round( avail * 100 );
          if ( avail != hundredths / 100.0 )
            return "Availability must have at most two decimal places";
          if ( commit )
            m_available100 = hundredths;
          return null;
        }
        return "Not number: " + Utils.objectsString( newValue );

      case Comment:
        // new value can be of any type
        if ( commit )
          m_comment = newValue == null ? null : newValue.toString();
        return null;

      case Calendar:
        // check new value is calendar or null
        if ( newValue == null )
        {
          if ( commit )
            m_calendar = null;
          return null;
        }
        if ( newValue instanceof Calendar calendar )
        {
          if ( commit )
            m_calendar = calendar;
          return null;
        }
        return "Not calendar: " + Utils.objectsString( newValue );

      case Cost:
      default:
        return "Not implemented";
    }
  }

}
